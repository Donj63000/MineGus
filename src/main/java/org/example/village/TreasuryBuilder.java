package org.example.village;

import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Lectern;
import org.bukkit.block.data.Directional;
import org.bukkit.block.data.type.Chest;
import org.bukkit.block.data.type.Stairs;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BookMeta;
import org.example.Village;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;

/**
 * Construit le complexe souterrain de stockage du donjon de {@code /village}.
 *
 * <p>Le plan est orienté vers le nord : une salle principale de 50 × 50 blocs
 * prolonge un couloir de 10 × 90 blocs, auquel quatre salles de 40 × 20 blocs
 * sont raccordées. Toutes les dimensions désignent l'espace intérieur utile ;
 * les murs de pierre ont exactement un bloc d'épaisseur.</p>
 */
public final class TreasuryBuilder {

    private static final int BODY_DEPTH = 15;
    private static final int FLOOR_OFFSET = -18;
    private static final int ROOM_CLEAR_HEIGHT = 15;
    private static final int CORRIDOR_CLEAR_HEIGHT = 5;
    private static final int WALL_THICKNESS = 1;

    private static final int MAIN_ROOM_WIDTH = 50;
    private static final int MAIN_ROOM_DEPTH = 50;
    private static final int SIDE_ROOM_WIDTH = 40;
    private static final int SIDE_ROOM_DEPTH = 20;
    private static final int CORRIDOR_WIDTH = 10;
    private static final int CORRIDOR_LENGTH = 90;

    private static final int STAIR_WIDTH = 2;
    private static final int STAIR_MIN_X_OFFSET = -4;
    private static final int STAIR_START_Z_FROM_BODY_SOUTH = -2;
    private static final int ACCESS_TOP_OFFSET = 4;
    private static final int STAIR_OPEN_EXIT_STEPS = 3;

    private static final Material WALL_MATERIAL = Material.STONE_BRICKS;
    private static final Material FLOOR_MATERIAL = Material.POLISHED_DIORITE;
    private static final Material FLOOR_ACCENT = Material.SMOOTH_STONE;
    private static final Material CEILING_MATERIAL = Material.STONE_BRICKS;

    private TreasuryBuilder() {
    }

    /**
     * Profondeur maximale écrite sous le niveau principal du village.
     */
    public static int foundationDepth() {
        return -FLOOR_OFFSET;
    }

    /**
     * Vérifie que le sol, les plafonds et l'accès tiennent dans le monde.
     */
    public static boolean fitsVertically(World world, int baseY) {
        return world != null
                && baseY + FLOOR_OFFSET >= world.getMinHeight()
                && baseY + FLOOR_OFFSET + ROOM_CLEAR_HEIGHT
                + WALL_THICKNESS < world.getMaxHeight()
                && baseY + ACCESS_TOP_OFFSET < world.getMaxHeight();
    }

    /**
     * Prépare l'intégralité de la salle et renvoie son plan persistant.
     *
     * <p>Toutes les écritures de blocs passent par le callback transactionnel
     * fourni par {@link Village}. Les configurations de coffres, escaliers et
     * pupitre sont ajoutées après leur matériau afin de préserver le rollback.</p>
     */
    public static Plan build(Location villageCenter,
                             int radiusZ,
                             int baseY,
                             Queue<Runnable> queue,
                             TerrainManager.SetBlock setBlock) {
        Objects.requireNonNull(villageCenter, "villageCenter");
        Objects.requireNonNull(queue, "queue");
        Objects.requireNonNull(setBlock, "setBlock");

        World world = Objects.requireNonNull(
                villageCenter.getWorld(),
                "Le monde de la salle des coffres est obligatoire."
        );
        if (!fitsVertically(world, baseY)) {
            return null;
        }

        Geometry geometry = Geometry.from(
                world,
                villageCenter.getBlockX(),
                villageCenter.getBlockZ(),
                radiusZ,
                baseY
        );

        buildStorageComplex(queue, setBlock, geometry);
        buildOpenings(queue, setBlock, geometry);
        buildStaircase(queue, world, setBlock, geometry);
        decorateComplex(queue, world, setBlock, geometry);

        List<VillageTreasury.BlockPoint> containers =
                buildChestGalleries(queue, world, setBlock, geometry);
        VillageTreasury.BlockPoint ledger =
                buildCentralLedger(queue, setBlock, geometry);
        List<Location> guardAnchors = guardAnchors(world, geometry);

        VillageTreasury.Cuboid roomBounds = cuboid(
                new Rect(
                        geometry.envelope().minX() + WALL_THICKNESS,
                        geometry.envelope().maxX() - WALL_THICKNESS,
                        geometry.envelope().minZ() + WALL_THICKNESS,
                        geometry.envelope().maxZ() - WALL_THICKNESS
                ),
                geometry.floorY() + 1,
                geometry.roomCeilingY() - 1
        );
        List<VillageTreasury.Cuboid> protectedZones = new ArrayList<>();
        for (Room room : geometry.rooms()) {
            protectedZones.add(cuboid(
                    room.interior().expand(WALL_THICKNESS),
                    geometry.floorY(),
                    geometry.roomCeilingY()
            ));
        }
        protectedZones.add(cuboid(
                geometry.corridor().expand(WALL_THICKNESS),
                geometry.floorY(),
                geometry.corridorCeilingY()
        ));
        protectedZones.add(VillageTreasury.Cuboid.normalized(
                geometry.stairMinX() - 1,
                geometry.stairMaxX() + 1,
                geometry.floorY(),
                baseY + ACCESS_TOP_OFFSET,
                geometry.southWallZ() - 1,
                geometry.stairStartZ() + 1
        ));

        return new Plan(
                roomBounds,
                protectedZones,
                containers,
                ledger,
                List.of(),
                guardAnchors,
                new Location(
                        world,
                        geometry.axisX() - 0.5D,
                        geometry.floorY() + 1.0D,
                        geometry.mainRoom().interior().centerZ() + 0.5D
                )
        );
    }

    /**
     * Je construis chaque branche séparément pour ne jamais creuser la roche
     * comprise entre les quatre salles latérales.
     */
    private static void buildStorageComplex(
            Queue<Runnable> queue,
            TerrainManager.SetBlock setBlock,
            Geometry geometry) {
        for (Room room : geometry.rooms()) {
            enqueueVolume(
                    queue,
                    setBlock,
                    room.interior(),
                    geometry.floorY(),
                    geometry.roomCeilingY()
            );
        }
        enqueueVolume(
                queue,
                setBlock,
                geometry.corridor(),
                geometry.floorY(),
                geometry.corridorCeilingY()
        );
    }

    private static void enqueueVolume(
            Queue<Runnable> queue,
            TerrainManager.SetBlock setBlock,
            Rect interior,
            int floorY,
            int ceilingY) {
        Rect structure = interior.expand(WALL_THICKNESS);
        for (int x = structure.minX(); x <= structure.maxX(); x++) {
            for (int z = structure.minZ(); z <= structure.maxZ(); z++) {
                int columnX = x;
                int columnZ = z;
                queue.add(() -> {
                    for (int y = floorY; y <= ceilingY; y++) {
                        boolean floor = y == floorY;
                        boolean ceiling = y == ceilingY;
                        boolean wall = !interior.contains(columnX, columnZ);
                        Material material;
                        if (floor) {
                            material = floorMaterial(columnX, columnZ);
                        } else if (ceiling) {
                            material = CEILING_MATERIAL;
                        } else if (wall) {
                            material = WALL_MATERIAL;
                        } else {
                            material = Material.AIR;
                        }
                        setBlock.set(columnX, y, columnZ, material);
                    }
                });
            }
        }
    }

    private static Material floorMaterial(int x, int z) {
        return Math.floorMod(x * 31 + z * 17, 7) == 0
                ? FLOOR_ACCENT
                : FLOOR_MATERIAL;
    }

    /**
     * Les six passages sont recreusés après les volumes : les intersections de
     * murs ne peuvent donc jamais reboucher une entrée selon l'ordre des tâches.
     */
    private static void buildOpenings(
            Queue<Runnable> queue,
            TerrainManager.SetBlock setBlock,
            Geometry geometry) {
        int feetY = geometry.floorY() + 1;
        for (Opening opening : geometry.openings()) {
            queue.add(() -> {
                for (int x = opening.rect().minX();
                     x <= opening.rect().maxX();
                     x++) {
                    for (int z = opening.rect().minZ();
                         z <= opening.rect().maxZ();
                         z++) {
                        for (int y = feetY; y <= feetY + 2; y++) {
                            setBlock.set(x, y, z, Material.AIR);
                        }
                    }
                }
            });
        }
    }

    private static void buildStaircase(
            Queue<Runnable> queue,
            World world,
            TerrainManager.SetBlock setBlock,
            Geometry geometry) {
        for (int step = 0; step < geometry.stairSteps(); step++) {
            int stairZ = geometry.stairStartZ() - step;
            int stairY = geometry.baseY() - step;
            int currentStep = step;
            boolean openExit = currentStep >= geometry.stairSteps()
                    - STAIR_OPEN_EXIT_STEPS;

            queue.add(() -> {
                buildStairSupport(setBlock, geometry, stairY, stairZ);
                if (!openExit) {
                    buildEnclosedStairSection(
                            setBlock,
                            geometry,
                            stairY,
                            stairZ,
                            currentStep
                    );
                } else {
                    for (int y = stairY; y <= stairY + 3; y++) {
                        setBlock.set(
                                geometry.stairMinX() - 1,
                                y,
                                stairZ,
                                y == stairY ? Material.SMOOTH_QUARTZ : Material.AIR
                        );
                        setBlock.set(
                                geometry.stairMaxX() + 1,
                                y,
                                stairZ,
                                y == stairY ? Material.SMOOTH_QUARTZ : Material.AIR
                        );
                    }
                }

                for (int x = geometry.stairMinX();
                     x <= geometry.stairMaxX();
                     x++) {
                    for (int head = 1; head <= 3; head++) {
                        setBlock.set(x, stairY + head, stairZ, Material.AIR);
                    }
                    setBlock.set(x, stairY, stairZ, Material.QUARTZ_STAIRS);
                }
            });
            queue.add(() -> {
                for (int x = geometry.stairMinX();
                     x <= geometry.stairMaxX();
                     x++) {
                    configureStair(world, x, stairY, stairZ, BlockFace.SOUTH);
                }
            });
        }

        buildOpenTopArch(queue, setBlock, geometry);
        buildBottomLanding(queue, setBlock, geometry);
    }

    private static void buildStairSupport(
            TerrainManager.SetBlock setBlock,
            Geometry geometry,
            int stairY,
            int stairZ) {
        for (int x = geometry.stairMinX() - 1;
             x <= geometry.stairMaxX() + 1;
             x++) {
            setBlock.set(x, stairY - 1, stairZ, Material.OBSIDIAN);
        }
    }

    private static void buildEnclosedStairSection(
            TerrainManager.SetBlock setBlock,
            Geometry geometry,
            int stairY,
            int stairZ,
            int step) {
        for (int y = stairY; y <= stairY + 4; y++) {
            Material wall;
            if (y == stairY || y == stairY + 4) {
                wall = Material.OBSIDIAN;
            } else if (step % 3 == 1 && y == stairY + 2) {
                wall = Material.SEA_LANTERN;
            } else if (y == stairY + 3) {
                wall = Material.GOLD_BLOCK;
            } else {
                wall = Material.SMOOTH_QUARTZ;
            }
            setBlock.set(geometry.stairMinX() - 1, y, stairZ, wall);
            setBlock.set(geometry.stairMaxX() + 1, y, stairZ, wall);
        }
        for (int x = geometry.stairMinX();
             x <= geometry.stairMaxX();
             x++) {
            setBlock.set(
                    x,
                    stairY + 4,
                    stairZ,
                    step % 4 == 0 ? Material.SEA_LANTERN : Material.SMOOTH_QUARTZ
            );
        }
    }

    private static void buildOpenTopArch(
            Queue<Runnable> queue,
            TerrainManager.SetBlock setBlock,
            Geometry geometry) {
        int archZ = geometry.stairStartZ() + 1;
        queue.add(() -> {
            for (int x = geometry.stairMinX() - 1;
                 x <= geometry.stairMaxX() + 1;
                 x++) {
                setBlock.set(x, geometry.baseY(), archZ, Material.CHISELED_QUARTZ_BLOCK);
                for (int y = geometry.baseY() + 1;
                     y <= geometry.baseY() + 3;
                     y++) {
                    setBlock.set(x, y, archZ, Material.AIR);
                }
            }
            for (int y = geometry.baseY() + 1;
                 y <= geometry.baseY() + 3;
                 y++) {
                Material material = y == geometry.baseY() + 2
                        ? Material.SEA_LANTERN
                        : Material.QUARTZ_PILLAR;
                setBlock.set(geometry.stairMinX() - 1, y, archZ, material);
                setBlock.set(geometry.stairMaxX() + 1, y, archZ, material);
            }
            for (int x = geometry.stairMinX() - 1;
                 x <= geometry.stairMaxX() + 1;
                 x++) {
                setBlock.set(
                        x,
                        geometry.baseY() + 4,
                        archZ,
                        x == geometry.stairMinX() - 1
                                || x == geometry.stairMaxX() + 1
                                ? Material.GOLD_BLOCK
                                : Material.CHISELED_QUARTZ_BLOCK
                );
            }
        });
    }

    private static void buildBottomLanding(
            Queue<Runnable> queue,
            TerrainManager.SetBlock setBlock,
            Geometry geometry) {
        queue.add(() -> {
            for (int x = geometry.stairMinX();
                 x <= geometry.stairMaxX();
                 x++) {
                setBlock.set(x, geometry.floorY(), geometry.southWallZ(), FLOOR_MATERIAL);
                for (int y = geometry.floorY() + 1;
                     y <= geometry.floorY() + 3;
                     y++) {
                    setBlock.set(x, y, geometry.southWallZ(), Material.AIR);
                }
            }
        });
    }

    private static void configureStair(World world,
                                       int x,
                                       int y,
                                       int z,
                                       BlockFace facing) {
        Block block = world.getBlockAt(x, y, z);
        if (!(block.getBlockData() instanceof Stairs stairs)) {
            return;
        }
        stairs.setFacing(facing);
        stairs.setHalf(Stairs.Half.BOTTOM);
        stairs.setShape(Stairs.Shape.STRAIGHT);
        block.setBlockData(stairs, false);
    }

    /**
     * Je reprends l'esprit du plan avec des murs en pierre, un sol gris clair,
     * des couronnements, des torches murales et une lumière de plafond sûre.
     */
    private static void decorateComplex(
            Queue<Runnable> queue,
            World world,
            TerrainManager.SetBlock setBlock,
            Geometry geometry) {
        for (Room room : geometry.rooms()) {
            decorateRoom(queue, world, setBlock, geometry, room);
        }
        decorateCorridor(queue, world, setBlock, geometry);
    }

    private static void decorateRoom(
            Queue<Runnable> queue,
            World world,
            TerrainManager.SetBlock setBlock,
            Geometry geometry,
            Room room) {
        Rect interior = room.interior();
        int lightY = geometry.floorY() + 4;
        int ceilingLightY = geometry.roomCeilingY();

        if (room == geometry.mainRoom()) {
            for (int offset : new int[]{12, 37}) {
                int x = interior.minX() + offset;
                placeWallTorch(
                        queue,
                        world,
                        setBlock,
                        x,
                        lightY,
                        interior.maxZ(),
                        BlockFace.NORTH
                );
                placeWallTorch(
                        queue,
                        world,
                        setBlock,
                        x,
                        lightY,
                        interior.minZ(),
                        BlockFace.SOUTH
                );
            }
        }

        int[] zOffsets = room == geometry.mainRoom()
                ? new int[]{9, 24, 39}
                : new int[]{4, 15};
        for (int offset : zOffsets) {
            int z = interior.minZ() + offset;
            placeWallTorch(
                    queue,
                    world,
                    setBlock,
                    interior.minX(),
                    lightY,
                    z,
                    BlockFace.EAST
            );
            placeWallTorch(
                    queue,
                    world,
                    setBlock,
                    interior.maxX(),
                    lightY,
                    z,
                    BlockFace.WEST
            );
        }

        for (int x = interior.minX() + 6;
             x <= interior.maxX() - 6;
             x += 9) {
            for (int z = interior.minZ() + 5;
                 z <= interior.maxZ() - 5;
                 z += 9) {
                int lightX = x;
                int lightZ = z;
                queue.add(() -> setBlock.set(
                        lightX,
                        ceilingLightY,
                        lightZ,
                        Material.SEA_LANTERN
                ));
            }
        }

        // À quinze blocs du sol, les lanternes éclairent la voûte seulement.
        // Je place une lumière invisible au centre de chaque carré de 8 blocs.
        for (int x = interior.minX(); x <= interior.maxX(); x += 8) {
            for (int z = interior.minZ(); z <= interior.maxZ(); z += 8) {
                int lightX = (x + Math.min(x + 7, interior.maxX())) >> 1;
                int lightZ = (z + Math.min(z + 7, interior.maxZ())) >> 1;
                queue.add(() -> setBlock.set(
                        lightX, geometry.floorY() + 3, lightZ, Material.LIGHT
                ));
            }
        }
    }

    private static void decorateCorridor(
            Queue<Runnable> queue,
            World world,
            TerrainManager.SetBlock setBlock,
            Geometry geometry) {
        Rect corridor = geometry.corridor();
        int torchY = geometry.floorY() + 3;
        for (int z = corridor.maxZ() - 9;
             z >= corridor.minZ() + 8;
             z -= 18) {
            int torchZ = z;
            placeWallTorch(
                    queue,
                    world,
                    setBlock,
                    corridor.minX(),
                    torchY,
                    torchZ,
                    BlockFace.EAST
            );
            placeWallTorch(
                    queue,
                    world,
                    setBlock,
                    corridor.maxX(),
                    torchY,
                    torchZ,
                    BlockFace.WEST
            );
        }

        for (int z = corridor.minZ() + 5;
             z <= corridor.maxZ() - 5;
             z += 10) {
            int lightZ = z;
            queue.add(() -> {
                setBlock.set(
                        geometry.axisX() - 1,
                        geometry.corridorCeilingY(),
                        lightZ,
                        Material.SEA_LANTERN
                );
                setBlock.set(
                        geometry.axisX(),
                        geometry.corridorCeilingY(),
                        lightZ,
                        Material.SEA_LANTERN
                );
            });
        }
    }

    private static void placeWallTorch(
            Queue<Runnable> queue,
            World world,
            TerrainManager.SetBlock setBlock,
            int x,
            int y,
            int z,
            BlockFace facing) {
        queue.add(() -> setBlock.set(x, y, z, Material.WALL_TORCH));
        queue.add(() -> configureWallTorch(world, x, y, z, facing));
    }

    private static void configureWallTorch(
            World world,
            int x,
            int y,
            int z,
            BlockFace facing) {
        Block block = world.getBlockAt(x, y, z);
        if (!(block.getBlockData() instanceof Directional directional)) {
            return;
        }
        directional.setFacing(facing);
        block.setBlockData(directional, false);
    }

    private static List<VillageTreasury.BlockPoint> buildChestGalleries(
            Queue<Runnable> queue,
            World world,
            TerrainManager.SetBlock setBlock,
            Geometry geometry) {
        List<ChestPlacement> placements = new ArrayList<>();
        for (Room room : geometry.rooms()) {
            Rect interior = room.interior();
            int[] chestX = {
                    interior.minX() + 4,
                    interior.minX() + 10,
                    interior.minX() + 16,
                    interior.maxX() - 16,
                    interior.maxX() - 10,
                    interior.maxX() - 4
            };
            int northZ = interior.minZ() + 3;
            int southZ = interior.maxZ() - 3;
            for (int x : chestX) {
                placements.add(new ChestPlacement(
                        x,
                        geometry.floorY() + 1,
                        northZ,
                        BlockFace.SOUTH,
                        room.kind()
                ));
                placements.add(new ChestPlacement(
                        x,
                        geometry.floorY() + 1,
                        southZ,
                        BlockFace.NORTH,
                        room.kind()
                ));
            }
        }

        Set<VillageTreasury.BlockPoint> points = new LinkedHashSet<>();
        for (ChestPlacement placement : placements) {
            VillageTreasury.BlockPoint point = new VillageTreasury.BlockPoint(
                    placement.x(),
                    placement.y(),
                    placement.z()
            );
            if (!points.add(point)) {
                continue;
            }
            queue.add(() -> {
                setBlock.set(
                        placement.x(),
                        placement.y() - 1,
                        placement.z(),
                        storageFloor(placement.roomKind())
                );
                setBlock.set(
                        placement.x(),
                        placement.y(),
                        placement.z(),
                        Material.CHEST
                );
                setBlock.set(
                        placement.x(),
                        placement.y() + 1,
                        placement.z(),
                        Material.AIR
                );
            });
            queue.add(() -> configureChest(
                    world,
                    placement.x(),
                    placement.y(),
                    placement.z(),
                    placement.facing()
            ));
        }
        return List.copyOf(points);
    }

    private static Material storageFloor(RoomKind kind) {
        return switch (kind) {
            case CONSTRUCTION -> Material.GOLD_BLOCK;
            case MIXED -> Material.COPPER_BLOCK;
            case NATURAL -> Material.EMERALD_BLOCK;
            case OTHER -> Material.LAPIS_BLOCK;
            case VALUABLES -> Material.DIAMOND_BLOCK;
        };
    }

    private static void configureChest(World world,
                                       int x,
                                       int y,
                                       int z,
                                       BlockFace facing) {
        Block block = world.getBlockAt(x, y, z);
        if (!(block.getBlockData() instanceof Chest chest)) {
            return;
        }
        chest.setFacing(facing);
        chest.setType(Chest.Type.SINGLE);
        block.setBlockData(chest, false);
    }

    private static VillageTreasury.BlockPoint buildCentralLedger(
            Queue<Runnable> queue,
            TerrainManager.SetBlock setBlock,
            Geometry geometry) {
        VillageTreasury.BlockPoint point = new VillageTreasury.BlockPoint(
                geometry.axisX() - 1,
                geometry.floorY() + 1,
                geometry.mainRoom().interior().centerZ()
        );
        queue.add(() -> {
            setBlock.set(point.x(), point.y() - 1, point.z(), Material.GOLD_BLOCK);
            setBlock.set(point.x(), point.y(), point.z(), Material.LECTERN);
        });
        queue.add(() -> configureLedger(geometry, point));
        return point;
    }

    private static void configureLedger(
            Geometry geometry,
            VillageTreasury.BlockPoint point) {
        Block block = geometry.world().getBlockAt(point.x(), point.y(), point.z());
        if (!(block.getState() instanceof Lectern lectern)) {
            return;
        }

        ItemStack book = new ItemStack(Material.WRITTEN_BOOK);
        if (book.getItemMeta() instanceof BookMeta meta) {
            meta.setTitle("Grand registre des impôts");
            meta.setAuthor("Couronne de MineGus");
            meta.setGeneration(BookMeta.Generation.ORIGINAL);
            meta.setPages(
                    ChatColor.GOLD + "" + ChatColor.BOLD
                            + "SALLE DES COFFRES\n\n"
                            + ChatColor.BLACK
                            + "Cette réserve appartient au roi qui a fondé "
                            + "la ville avec /village.",
                    ChatColor.DARK_RED + "" + ChatColor.BOLD
                            + "IMPÔT ROYAL\n\n"
                            + ChatColor.BLACK
                            + "Une ressource aléatoire est collectée aux "
                            + "intervalles configurés par le serveur.",
                    ChatColor.DARK_GREEN + "" + ChatColor.BOLD
                            + "CINQ RÉSERVES\n\n"
                            + ChatColor.BLACK
                            + "Construction, ressources, équipement, redstone "
                            + "et objets précieux disposent de leur salle.",
                    ChatColor.DARK_BLUE + "" + ChatColor.BOLD
                            + "GARDE ROYALE\n\n"
                            + ChatColor.BLACK
                            + "Quatre sentinelles protègent le registre et les "
                            + "soixante coffres de la couronne."
            );
            book.setItemMeta(meta);
        }
        lectern.getSnapshotInventory().setItem(0, book);
        lectern.update(true, false);
    }

    private static List<Location> guardAnchors(
            World world,
            Geometry geometry) {
        double y = geometry.floorY() + 1.0D;
        int centerZ = geometry.mainRoom().interior().centerZ();
        return List.of(
                new Location(world, geometry.axisX() - 5.5D, y, centerZ + 5.5D),
                new Location(world, geometry.axisX() + 3.5D, y, centerZ + 5.5D),
                new Location(world, geometry.axisX() - 5.5D, y, centerZ - 4.5D),
                new Location(world, geometry.axisX() + 3.5D, y, centerZ - 4.5D)
        );
    }

    private static VillageTreasury.Cuboid cuboid(
            Rect rect,
            int minY,
            int maxY) {
        return VillageTreasury.Cuboid.normalized(
                rect.minX(),
                rect.maxX(),
                minY,
                maxY,
                rect.minZ(),
                rect.maxZ()
        );
    }

    public record Plan(
            VillageTreasury.Cuboid roomBounds,
            List<VillageTreasury.Cuboid> protectedZones,
            List<VillageTreasury.BlockPoint> containers,
            VillageTreasury.BlockPoint ledger,
            List<VillageTreasury.BlockPoint> doors,
            List<Location> guardAnchors,
            Location roomAnchor) {

        public Plan {
            Objects.requireNonNull(roomBounds, "roomBounds");
            protectedZones = List.copyOf(Objects.requireNonNull(
                    protectedZones,
                    "protectedZones"
            ));
            containers = List.copyOf(Objects.requireNonNull(
                    containers,
                    "containers"
            ));
            Objects.requireNonNull(ledger, "ledger");
            doors = List.copyOf(Objects.requireNonNull(doors, "doors"));
            if (containers.size() != VillageTreasury.REQUIRED_CONTAINER_COUNT
                    || !doors.isEmpty()) {
                throw new IllegalArgumentException(
                        "Plan de chambre forte incomplet."
                );
            }

            List<Location> clonedAnchors = new ArrayList<>();
            for (Location anchor : Objects.requireNonNull(
                    guardAnchors,
                    "guardAnchors"
            )) {
                if (anchor != null) {
                    clonedAnchors.add(anchor.clone());
                }
            }
            if (clonedAnchors.size() != VillageTreasury.REQUIRED_GUARD_COUNT) {
                throw new IllegalArgumentException(
                        "La chambre forte exige quatre postes de garde."
                );
            }
            guardAnchors = List.copyOf(clonedAnchors);
            roomAnchor = Objects.requireNonNull(roomAnchor, "roomAnchor").clone();
        }
    }

    private enum RoomKind {
        CONSTRUCTION,
        MIXED,
        NATURAL,
        OTHER,
        VALUABLES
    }

    private record Rect(int minX, int maxX, int minZ, int maxZ) {

        private Rect {
            if (minX > maxX || minZ > maxZ) {
                throw new IllegalArgumentException("Rectangle inversé.");
            }
        }

        private int width() {
            return maxX - minX + 1;
        }

        private int depth() {
            return maxZ - minZ + 1;
        }

        private int centerZ() {
            return Math.floorDiv(minZ + maxZ, 2);
        }

        private boolean contains(int x, int z) {
            return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
        }

        private Rect expand(int amount) {
            return new Rect(
                    minX - amount,
                    maxX + amount,
                    minZ - amount,
                    maxZ + amount
            );
        }
    }

    private record Room(RoomKind kind, Rect interior) {
    }

    private record Opening(Rect rect) {
    }

    private record ChestPlacement(
            int x,
            int y,
            int z,
            BlockFace facing,
            RoomKind roomKind) {
    }

    private record Geometry(
            World world,
            int axisX,
            int baseY,
            int floorY,
            int roomCeilingY,
            int corridorCeilingY,
            int southWallZ,
            Rect corridor,
            Room mainRoom,
            List<Room> rooms,
            List<Opening> openings,
            Rect envelope,
            int stairMinX,
            int stairMaxX,
            int stairStartZ,
            int stairEndZ,
            int stairSteps) {

        private Geometry {
            rooms = List.copyOf(rooms);
            openings = List.copyOf(openings);
        }

        private static Geometry from(
                World world,
                int villageCenterX,
                int villageCenterZ,
                int radiusZ,
                int baseY) {
            int safeRadiusZ = Math.max(4, radiusZ);
            int bodySouthZ = villageCenterZ - safeRadiusZ + 1;
            int stairStartZ = bodySouthZ
                    + STAIR_START_Z_FROM_BODY_SOUTH;
            int floorY = baseY + FLOOR_OFFSET;
            int stairSteps = baseY - (floorY + 1) + 1;
            int stairEndZ = stairStartZ - stairSteps + 1;
            int southWallZ = stairEndZ - 1;

            /*
             * Je décale l'axe d'un demi-bloc afin que les deux cases centrales
             * du plan coïncident exactement avec la volée ouest du donjon.
             */
            int axisX = villageCenterX - 3;
            Rect corridor = new Rect(
                    axisX - CORRIDOR_WIDTH / 2,
                    axisX + CORRIDOR_WIDTH / 2 - 1,
                    southWallZ - CORRIDOR_LENGTH,
                    southWallZ - 1
            );
            Rect mainInterior = new Rect(
                    axisX - MAIN_ROOM_WIDTH / 2,
                    axisX + MAIN_ROOM_WIDTH / 2 - 1,
                    southWallZ - CORRIDOR_LENGTH - MAIN_ROOM_DEPTH - 1,
                    southWallZ - CORRIDOR_LENGTH - 2
            );

            int westMaxX = corridor.minX() - 2;
            int eastMinX = corridor.maxX() + 2;
            int southSideMinZ = southWallZ - 35;
            int northSideMinZ = southWallZ - 75;
            Room main = new Room(RoomKind.CONSTRUCTION, mainInterior);
            Room mixed = new Room(
                    RoomKind.MIXED,
                    new Rect(
                            westMaxX - SIDE_ROOM_WIDTH + 1,
                            westMaxX,
                            northSideMinZ,
                            northSideMinZ + SIDE_ROOM_DEPTH - 1
                    )
            );
            Room natural = new Room(
                    RoomKind.NATURAL,
                    new Rect(
                            eastMinX,
                            eastMinX + SIDE_ROOM_WIDTH - 1,
                            northSideMinZ,
                            northSideMinZ + SIDE_ROOM_DEPTH - 1
                    )
            );
            Room other = new Room(
                    RoomKind.OTHER,
                    new Rect(
                            westMaxX - SIDE_ROOM_WIDTH + 1,
                            westMaxX,
                            southSideMinZ,
                            southSideMinZ + SIDE_ROOM_DEPTH - 1
                    )
            );
            Room valuables = new Room(
                    RoomKind.VALUABLES,
                    new Rect(
                            eastMinX,
                            eastMinX + SIDE_ROOM_WIDTH - 1,
                            southSideMinZ,
                            southSideMinZ + SIDE_ROOM_DEPTH - 1
                    )
            );
            List<Room> rooms = List.of(main, mixed, natural, other, valuables);

            int openingMinX = axisX - 1;
            List<Opening> openings = List.of(
                    new Opening(new Rect(
                            openingMinX,
                            openingMinX + 1,
                            southWallZ,
                            southWallZ
                    )),
                    new Opening(new Rect(
                            openingMinX,
                            openingMinX + 1,
                            corridor.minZ() - 1,
                            corridor.minZ() - 1
                    )),
                    sideOpening(corridor.minX() - 1, northSideMinZ + 9),
                    sideOpening(corridor.maxX() + 1, northSideMinZ + 9),
                    sideOpening(corridor.minX() - 1, southSideMinZ + 9),
                    sideOpening(corridor.maxX() + 1, southSideMinZ + 9)
            );

            Rect envelope = new Rect(
                    mixed.interior().minX() - 1,
                    natural.interior().maxX() + 1,
                    mainInterior.minZ() - 1,
                    southWallZ
            );
            int stairMinX = villageCenterX + STAIR_MIN_X_OFFSET;
            int stairMaxX = stairMinX + STAIR_WIDTH - 1;

            if (mainInterior.width() != MAIN_ROOM_WIDTH
                    || mainInterior.depth() != MAIN_ROOM_DEPTH
                    || corridor.width() != CORRIDOR_WIDTH
                    || corridor.depth() != CORRIDOR_LENGTH
                    || rooms.stream()
                    .skip(1)
                    .anyMatch(room -> room.interior().width()
                            != SIDE_ROOM_WIDTH
                            || room.interior().depth() != SIDE_ROOM_DEPTH)
                    || stairSteps < 2
                    || stairMinX != openingMinX
                    || stairMaxX != openingMinX + 1
                    || stairEndZ != southWallZ + 1) {
                throw new IllegalStateException(
                        "Géométrie invalide pour le plan du trésor."
                );
            }

            return new Geometry(
                    Objects.requireNonNull(world, "world"),
                    axisX,
                    baseY,
                    floorY,
                    floorY + ROOM_CLEAR_HEIGHT + 1,
                    floorY + CORRIDOR_CLEAR_HEIGHT + 1,
                    southWallZ,
                    corridor,
                    main,
                    rooms,
                    openings,
                    envelope,
                    stairMinX,
                    stairMaxX,
                    stairStartZ,
                    stairEndZ,
                    stairSteps
            );
        }

        private static Opening sideOpening(int x, int firstZ) {
            return new Opening(new Rect(x, x, firstZ, firstZ + 1));
        }
    }
}
