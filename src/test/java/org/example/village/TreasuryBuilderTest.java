package org.example.village;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TreasuryBuilderTest {

    private static final int BASE_Y = 64;
    private static final int FLOOR_Y = 46;
    private static final int FEET_Y = FLOOR_Y + 1;
    private static final int CORRIDOR_CEILING_Y = 52;
    private static final int ROOM_CEILING_Y = 62;

    private static final Interior CORRIDOR = new Interior(
            "couloir principal",
            -8,
            1,
            -119,
            -30,
            CORRIDOR_CEILING_Y
    );

    private static final Interior MAIN_ROOM = new Interior(
            "salle principale",
            -28,
            21,
            -170,
            -121,
            ROOM_CEILING_Y
    );

    private static final List<Interior> CHEST_ROOMS = List.of(
            MAIN_ROOM,
            new Interior(
                    "salle ouest nord",
                    -49,
                    -10,
                    -104,
                    -85,
                    ROOM_CEILING_Y
            ),
            new Interior(
                    "salle est nord",
                    3,
                    42,
                    -104,
                    -85,
                    ROOM_CEILING_Y
            ),
            new Interior(
                    "salle ouest sud",
                    -49,
                    -10,
                    -64,
                    -45,
                    ROOM_CEILING_Y
            ),
            new Interior(
                    "salle est sud",
                    3,
                    42,
                    -64,
                    -45,
                    ROOM_CEILING_Y
            )
    );

    @Test
    void putsFloorLevelLightWithinReachOfEveryRoomCell() {
        Map<String, Material> blocks = buildTreasury().blocks();
        long wallTorches = blocks.values().stream()
                .filter(material -> material == Material.WALL_TORCH)
                .count();
        assertEquals(36, wallTorches);

        for (Interior interior : CHEST_ROOMS) {
            for (int x = interior.minX(); x <= interior.maxX(); x++) {
                for (int z = interior.minZ(); z <= interior.maxZ(); z++) {
                    boolean covered = false;
                    for (int dx = -8; dx <= 8 && !covered; dx++) {
                        for (int dz = -8; dz <= 8; dz++) {
                            if (Math.abs(dx) + Math.abs(dz) <= 8
                                    && blocks.get(key(x + dx, FLOOR_Y + 3, z + dz))
                                    == Material.LIGHT) {
                                covered = true;
                                break;
                            }
                        }
                    }
                    assertTrue(covered, interior.name() + " à " + x + ", " + z);
                }
            }
        }
    }

    @Test
    void zoneBarFollowsRoomsAndCorridorOutsideTheStairAndRock() {
        TreasuryBuilder.Plan plan = buildTreasury().plan();
        World world = plan.roomAnchor().getWorld();
        UUID worldId = UUID.randomUUID();
        when(world.getUID()).thenReturn(worldId);
        VillageTreasury treasury = new VillageTreasury(
                7, UUID.randomUUID(), worldId, "world",
                plan.roomBounds(), plan.protectedZones(),
                plan.containers(), plan.ledger(), plan.doors(), 0, 0, 0, 0);

        assertTrue(treasury.isInsideRoom(new Location(world, 0, FEET_Y, -130)));
        assertTrue(treasury.isInsideRoom(new Location(world, -3, FEET_Y, -70)));
        assertTrue(treasury.isInsideRoom(new Location(world, -9, FEET_Y, -95)));
        assertFalse(treasury.isInsideRoom(new Location(world, -20, FEET_Y, -70)));
        assertFalse(treasury.isInsideRoom(new Location(world, -3, 53, -70)));
        assertFalse(treasury.isInsideRoom(new Location(world, -3, FEET_Y + 1, -28)));
    }

    @Test
    void reproducesTheExactRoomAndCorridorGeometryFromThePlan() {
        BuiltTreasury built = buildTreasury();

        assertEquals(
                new VillageTreasury.Cuboid(
                        -49,
                        42,
                        FEET_Y,
                        ROOM_CEILING_Y - 1,
                        -170,
                        -30
                ),
                built.plan().roomBounds(),
                "Les limites persistées doivent englober exactement les "
                        + "espaces intérieurs du plan."
        );

        // Je contrôle chaque dalle afin qu'une dimension erronée ne puisse pas
        // être masquée par quelques points de contrôle placés aux angles.
        assertFloorAndCeiling(built.blocks(), CORRIDOR);
        for (Interior room : CHEST_ROOMS) {
            assertFloorAndCeiling(built.blocks(), room);
        }

        assertPerimeterWalls(built.blocks(), CORRIDOR);
        for (Interior room : CHEST_ROOMS) {
            assertPerimeterWalls(built.blocks(), room);
        }

        // Je vérifie les deux passages axiaux et les quatre accès latéraux.
        assertOpening(built.blocks(), new int[]{-4, -3}, new int[]{-29});
        assertOpening(built.blocks(), new int[]{-4, -3}, new int[]{-120});
        assertOpening(built.blocks(), new int[]{-9}, new int[]{-95, -94});
        assertOpening(built.blocks(), new int[]{2}, new int[]{-95, -94});
        assertOpening(built.blocks(), new int[]{-9}, new int[]{-55, -54});
        assertOpening(built.blocks(), new int[]{2}, new int[]{-55, -54});

        /*
         * Je garde les quatre blocs libres situés au-dessus des pieds sur les
         * deux cases centrales : le couloir possède ainsi cinq blocs de
         * hauteur utile entre son sol y=46 et son plafond y=52.
         */
        for (int z = CORRIDOR.minZ(); z <= CORRIDOR.maxZ(); z++) {
            for (int x = -4; x <= -3; x++) {
                assertPassable(
                        built.blocks(),
                        x,
                        FEET_Y,
                        z,
                        "Le chemin central du couloir est obstrué."
                );
                for (int y = FEET_Y + 1;
                     y < CORRIDOR_CEILING_Y;
                     y++) {
                    assertTrue(
                            isAir(built.blocks(), x, y, z),
                            "Le dégagement du couloir est insuffisant en "
                                    + key(x, y, z)
                    );
                }
            }
        }

        assertAllRoomsReachable(built.blocks());
    }

    @Test
    void distributesSixtyDistinctChestsAcrossTheFiveRooms() {
        BuiltTreasury built = buildTreasury();
        TreasuryBuilder.Plan plan = built.plan();

        assertEquals(60, plan.containers().size());
        assertEquals(
                60,
                new HashSet<>(plan.containers()).size(),
                "Chaque coffre fiscal doit posséder une coordonnée unique."
        );

        int[] chestsPerRoom = new int[CHEST_ROOMS.size()];
        for (VillageTreasury.BlockPoint chest : plan.containers()) {
            assertEquals(
                    FEET_Y,
                    chest.y(),
                    "Tous les coffres doivent reposer sur le sol y=46."
            );
            assertEquals(
                    Material.CHEST,
                    built.blocks().get(key(chest.x(), chest.y(), chest.z())),
                    "Le plan persistant doit désigner un véritable coffre."
            );

            int containingRooms = 0;
            for (int roomIndex = 0;
                 roomIndex < CHEST_ROOMS.size();
                 roomIndex++) {
                if (CHEST_ROOMS.get(roomIndex).contains(chest.x(), chest.z())) {
                    containingRooms++;
                    chestsPerRoom[roomIndex]++;
                }
            }
            assertEquals(
                    1,
                    containingRooms,
                    "Chaque coffre doit appartenir à une seule salle du plan."
            );
            assertTrue(
                    plan.protectedZones().stream().anyMatch(zone -> zone.contains(
                            chest.x(),
                            chest.y(),
                            chest.z()
                    )),
                    "Chaque coffre doit se trouver dans une zone protégée."
            );
        }

        for (int roomIndex = 0;
             roomIndex < CHEST_ROOMS.size();
             roomIndex++) {
            assertEquals(
                    12,
                    chestsPerRoom[roomIndex],
                    "La " + CHEST_ROOMS.get(roomIndex).name()
                            + " doit contenir exactement douze coffres."
            );
        }

        assertTrue(MAIN_ROOM.contains(plan.ledger().x(), plan.ledger().z()));
        assertEquals(FEET_Y, plan.ledger().y());
        assertEquals(4, plan.guardAnchors().size());
        assertEquals(
                4,
                plan.guardAnchors().stream()
                        .map(location -> key(
                                location.getBlockX(),
                                location.getBlockY(),
                                location.getBlockZ()
                        ))
                        .distinct()
                        .count(),
                "Les quatre gardes doivent posséder des postes distincts."
        );
        assertTrue(plan.guardAnchors().stream().allMatch(anchor ->
                anchor.getBlockY() == FEET_Y
                        && CHEST_ROOMS.stream().anyMatch(room -> room.contains(
                        anchor.getBlockX(),
                        anchor.getBlockZ()
                ))));
        assertTrue(plan.doors().isEmpty());
        assertFalse(built.blocks().containsValue(Material.IRON_DOOR));
    }

    @Test
    void descendingStairStaysSeparateFromKeepAndJoinsTheSouthOpening() {
        World world = mockWorldWithInertBlocks();
        Map<String, Material> blocks = new HashMap<>();
        Queue<Runnable> queue = new LinkedList<>();
        TerrainManager.SetBlock setBlock =
                (x, y, z, material) -> blocks.put(key(x, y, z), material);

        /*
         * Je construis d'abord le donjon pour détecter toute régression réelle
         * provoquée par l'accès au trésor dans les mêmes coordonnées.
         */
        KeepBuilder.build(
                new Location(null, 0.0D, BASE_Y, 0.0D),
                10,
                BASE_Y,
                Material.STONE_BRICKS,
                queue,
                setBlock
        );
        TreasuryBuilder.Plan plan = TreasuryBuilder.build(
                new Location(world, 0.0D, BASE_Y, 0.0D),
                10,
                BASE_Y,
                queue,
                setBlock
        );

        assertNotNull(plan);
        drain(queue);

        // Je conserve intégralement l'escalier montant historique du donjon.
        for (int step = 0; step < 9; step++) {
            for (int x = 3; x <= 4; x++) {
                int stairY = BASE_Y + 1 + step;
                int stairZ = -12 - step;
                assertEquals(
                        Material.DARK_OAK_STAIRS,
                        blocks.get(key(x, stairY, stairZ)),
                        "La descente du trésor ne doit pas manger l'escalier "
                                + "montant du donjon."
                );
                assertTrue(isAir(blocks, x, stairY + 1, stairZ));
                assertTrue(isAir(blocks, x, stairY + 2, stairZ));
            }
        }

        // Je valide les dix-huit marches de la volée ouest, jusqu'à y=47.
        for (int step = 0; step < 18; step++) {
            int stairY = BASE_Y - step;
            int stairZ = -11 - step;
            for (int x = -4; x <= -3; x++) {
                assertEquals(
                        Material.QUARTZ_STAIRS,
                        blocks.get(key(x, stairY, stairZ)),
                        "Marche de trésor absente en "
                                + key(x, stairY, stairZ)
                );
                for (int head = 1; head <= 3; head++) {
                    assertTrue(
                            isAir(blocks, x, stairY + head, stairZ),
                            "Dégagement insuffisant au-dessus de la marche en "
                                    + key(x, stairY + head, stairZ)
                    );
                }
            }
        }

        for (int x = -4; x <= -3; x++) {
            assertSolid(blocks, x, FLOOR_Y, -29, "Sol du palier absent.");
            for (int y = FEET_Y; y <= FEET_Y + 2; y++) {
                assertEquals(
                        Material.AIR,
                        blocks.get(key(x, y, -29)),
                        "L'escalier doit rejoindre l'ouverture sud 2 x 3."
                );
            }
        }

        // Je protège également l'accès aux établis du donjon voisin.
        assertEquals(Material.SMITHING_TABLE, blocks.get(key(-6, 65, -15)));
        assertEquals(Material.ANVIL, blocks.get(key(-6, 65, -16)));
        assertEquals(Material.GRINDSTONE, blocks.get(key(-6, 65, -17)));
        assertEquals(Material.BARREL, blocks.get(key(-6, 65, -18)));
        assertEquals(Material.BARREL, blocks.get(key(-6, 65, -19)));
        for (int z = -19; z <= -15; z++) {
            assertTrue(
                    isAir(blocks, -5, 65, z),
                    "La façade de l'armurerie doit rester accessible en z=" + z
            );
        }

        assertTrue(plan.protectedZones().stream().anyMatch(zone ->
                zone.contains(-4, BASE_Y, -11)));
        assertTrue(plan.protectedZones().stream().anyMatch(zone ->
                zone.contains(-4, FEET_Y, -29)));
        assertTrue(plan.doors().isEmpty());
        assertFalse(blocks.containsValue(Material.IRON_DOOR));
    }

    @Test
    void enforcesTheExactVerticalLimitsOfTheNewPlan() {
        assertEquals(
                BASE_Y - FLOOR_Y,
                TreasuryBuilder.foundationDepth(),
                "La profondeur déclarée doit atteindre le sol y=46."
        );

        World exactWorld = mock(World.class);
        when(exactWorld.getMinHeight()).thenReturn(FLOOR_Y);
        when(exactWorld.getMaxHeight()).thenReturn(69);
        assertTrue(TreasuryBuilder.fitsVertically(exactWorld, BASE_Y));

        World notDeepEnough = mock(World.class);
        when(notDeepEnough.getMinHeight()).thenReturn(FLOOR_Y + 1);
        when(notDeepEnough.getMaxHeight()).thenReturn(320);
        assertFalse(TreasuryBuilder.fitsVertically(notDeepEnough, BASE_Y));

        World notHighEnough = mock(World.class);
        when(notHighEnough.getMinHeight()).thenReturn(-64);
        when(notHighEnough.getMaxHeight()).thenReturn(68);
        assertFalse(TreasuryBuilder.fitsVertically(notHighEnough, BASE_Y));
        assertFalse(TreasuryBuilder.fitsVertically(null, BASE_Y));
    }

    private static BuiltTreasury buildTreasury() {
        World world = mockWorldWithInertBlocks();
        Map<String, Material> blocks = new HashMap<>();
        Queue<Runnable> queue = new LinkedList<>();
        TreasuryBuilder.Plan plan = TreasuryBuilder.build(
                new Location(world, 0.0D, BASE_Y, 0.0D),
                10,
                BASE_Y,
                queue,
                (x, y, z, material) -> blocks.put(key(x, y, z), material)
        );

        assertNotNull(plan);
        assertFalse(queue.isEmpty());
        drain(queue);
        return new BuiltTreasury(plan, blocks);
    }

    private static void assertFloorAndCeiling(
            Map<String, Material> blocks,
            Interior interior) {
        assertEquals(
                interior.name().equals("couloir principal") ? 10 :
                        interior.name().equals("salle principale") ? 50 : 40,
                interior.width(),
                "Largeur incorrecte pour la " + interior.name() + "."
        );
        assertEquals(
                interior.name().equals("couloir principal") ? 90 :
                        interior.name().equals("salle principale") ? 50 : 20,
                interior.length(),
                "Longueur incorrecte pour la " + interior.name() + "."
        );

        for (int x = interior.minX(); x <= interior.maxX(); x++) {
            for (int z = interior.minZ(); z <= interior.maxZ(); z++) {
                assertSolid(
                        blocks,
                        x,
                        FLOOR_Y,
                        z,
                        "Le sol de la " + interior.name() + " est incomplet."
                );
                assertSolid(
                        blocks,
                        x,
                        interior.ceilingY(),
                        z,
                        "Le plafond de la " + interior.name()
                                + " est incomplet ou à la mauvaise hauteur."
                );
            }
        }
    }

    private static void assertPerimeterWalls(
            Map<String, Material> blocks,
            Interior interior) {
        int wallMinX = interior.minX() - 1;
        int wallMaxX = interior.maxX() + 1;
        int wallMinZ = interior.minZ() - 1;
        int wallMaxZ = interior.maxZ() + 1;

        for (int y = FEET_Y; y <= interior.ceilingY(); y++) {
            for (int x = wallMinX; x <= wallMaxX; x++) {
                assertWallUnlessOpening(blocks, x, y, wallMinZ, interior);
                assertWallUnlessOpening(blocks, x, y, wallMaxZ, interior);
            }
            for (int z = wallMinZ + 1; z < wallMaxZ; z++) {
                assertWallUnlessOpening(blocks, wallMinX, y, z, interior);
                assertWallUnlessOpening(blocks, wallMaxX, y, z, interior);
            }
        }
    }

    private static void assertWallUnlessOpening(
            Map<String, Material> blocks,
            int x,
            int y,
            int z,
            Interior interior) {
        if (isPlannedOpening(x, y, z)) {
            return;
        }
        assertSolid(
                blocks,
                x,
                y,
                z,
                "Le mur d'un bloc autour de la " + interior.name()
                        + " est incomplet."
        );
    }

    private static void assertOpening(
            Map<String, Material> blocks,
            int[] openingX,
            int[] openingZ) {
        for (int x : openingX) {
            for (int z : openingZ) {
                for (int y = FEET_Y; y <= FEET_Y + 2; y++) {
                    assertEquals(
                            Material.AIR,
                            blocks.get(key(x, y, z)),
                            "Le passage 2 x 3 doit être explicitement dégagé en "
                                    + key(x, y, z)
                    );
                }
                assertSolid(
                        blocks,
                        x,
                        FEET_Y + 3,
                        z,
                        "Le mur doit reprendre immédiatement au-dessus du "
                                + "passage 2 x 3."
                );
            }
        }
    }

    private static boolean isPlannedOpening(int x, int y, int z) {
        if (y < FEET_Y || y > FEET_Y + 2) {
            return false;
        }
        boolean axial = (x == -4 || x == -3)
                && (z == -29 || z == -120);
        boolean lateral = (x == -9 || x == 2)
                && (z == -95 || z == -94 || z == -55 || z == -54);
        return axial || lateral;
    }

    private static void assertAllRoomsReachable(Map<String, Material> blocks) {
        Point start = new Point(-4, -30);
        Set<Point> visited = new LinkedHashSet<>();
        Queue<Point> pending = new ArrayDeque<>();
        visited.add(start);
        pending.add(start);

        while (!pending.isEmpty()) {
            Point current = pending.poll();
            for (int[] direction : new int[][]{
                    {1, 0},
                    {-1, 0},
                    {0, 1},
                    {0, -1}
            }) {
                Point next = new Point(
                        current.x() + direction[0],
                        current.z() + direction[1]
                );
                if (!visited.contains(next)
                        && belongsToNavigablePlan(next.x(), next.z())
                        && isPassable(blocks, next.x(), FEET_Y, next.z())) {
                    visited.add(next);
                    pending.add(next);
                }
            }
        }

        for (Interior room : CHEST_ROOMS) {
            assertTrue(
                    visited.stream().anyMatch(point ->
                            room.contains(point.x(), point.z())),
                    "La " + room.name()
                            + " doit être accessible depuis le couloir principal."
            );
        }
    }

    private static boolean belongsToNavigablePlan(int x, int z) {
        if (CORRIDOR.contains(x, z)
                || CHEST_ROOMS.stream().anyMatch(room -> room.contains(x, z))) {
            return true;
        }
        return ((x == -4 || x == -3) && z == -120)
                || ((x == -9 || x == 2)
                && (z == -95 || z == -94 || z == -55 || z == -54));
    }

    private static void assertPassable(
            Map<String, Material> blocks,
            int x,
            int y,
            int z,
            String message) {
        assertTrue(isPassable(blocks, x, y, z), message + " " + key(x, y, z));
    }

    private static void assertSolid(
            Map<String, Material> blocks,
            int x,
            int y,
            int z,
            String message) {
        Material material = blocks.get(key(x, y, z));
        assertNotNull(material, message + " Bloc absent en " + key(x, y, z));
        assertTrue(
                material.isSolid(),
                message + " Matériau non solide " + material
                        + " en " + key(x, y, z)
        );
    }

    private static World mockWorldWithInertBlocks() {
        World world = mockWorld();
        Block inertBlock = mock(Block.class);
        when(world.getBlockAt(anyInt(), anyInt(), anyInt()))
                .thenReturn(inertBlock);
        return world;
    }

    private static World mockWorld() {
        World world = mock(World.class);
        when(world.getMinHeight()).thenReturn(-64);
        when(world.getMaxHeight()).thenReturn(320);
        return world;
    }

    private static void drain(Queue<Runnable> queue) {
        while (!queue.isEmpty()) {
            Runnable action = queue.poll();
            if (action != null) {
                action.run();
            }
        }
    }

    private static boolean isPassable(
            Map<String, Material> blocks,
            int x,
            int y,
            int z) {
        Material material = blocks.get(key(x, y, z));
        return material == null || !material.isSolid();
    }

    private static boolean isAir(
            Map<String, Material> blocks,
            int x,
            int y,
            int z) {
        Material material = blocks.get(key(x, y, z));
        return material == null || material.isAir();
    }

    private static String key(int x, int y, int z) {
        return x + ":" + y + ":" + z;
    }

    private record Interior(
            String name,
            int minX,
            int maxX,
            int minZ,
            int maxZ,
            int ceilingY) {

        private int width() {
            return maxX - minX + 1;
        }

        private int length() {
            return maxZ - minZ + 1;
        }

        private boolean contains(int x, int z) {
            return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
        }
    }

    private record Point(int x, int z) {
    }

    private record BuiltTreasury(
            TreasuryBuilder.Plan plan,
            Map<String, Material> blocks) {
    }
}
