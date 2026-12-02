package org.example.merchant;

import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.plugin.PluginMock;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.*;

class MerchantCatalogTest {
    private ServerMock server;
    private PluginMock plugin;
    private PlayerMock player;
    private MerchantManager manager;
    private Path data;

    @BeforeEach
    void setUp() throws Exception {
        server = MockBukkit.mock();
        server.addSimpleWorld("monde-marchand");
        plugin = MockBukkit.createMockPlugin();
        data = plugin.getDataFolder().toPath();
        Files.createDirectories(data);
        player = server.addPlayer();
        player.addAttachment(plugin, "mineplugin.marchand.open", true);
        player.addAttachment(plugin, "mineplugin.marchand.admin", true);
    }

    @AfterEach
    void tearDown() {
        if (manager != null) {
            manager.shutdown();
        }
        MockBukkit.unmock();
    }

    @Test
    void masqueLesOffresImpayablesEtRejetteLeCoutCombineEnEntier() throws Exception {
        writeCatalog("""
                  - {in: COBBLESTONE, out: STONE}
                  - {in: STONE, out: SMOOTH_STONE}
                  - {in_combo: {SAND: 1, GRAVEL: 0}, out: GLASS}
                """);
        manager = new MerchantManager(plugin);
        open();
        Inventory categories = player.getOpenInventory().getTopInventory();
        player.simulateInventoryClick(0);
        assertSame(categories, player.getOpenInventory().getTopInventory());
        server.getScheduler().performOneTick();
        Inventory offers = player.getOpenInventory().getTopInventory();
        assertNotSame(categories, offers);
        List<Material> visible = Arrays.stream(offers.getContents()).limit(45)
                .filter(Objects::nonNull).map(ItemStack::getType).toList();
        assertEquals(List.of(Material.STONE), visible);
    }

    @Test
    void migreUnQuotaEtLeRattacheALaMemeOffreApresReordonnancement() throws Exception {
        writeCatalog("""
                  - {in: COBBLESTONE, out: STONE}
                  - {in: SAND, out: GLASS, caps: {per_player_per_day: 1}}
                """);
        Path caps = data.resolve("merchant-caps.yml");
        YamlConfiguration old = new YamlConfiguration();
        old.set("next-reset-epoch-millis", System.currentTimeMillis() + 3_600_000L);
        old.set("players." + player.getUniqueId(), List.of(Map.of("offer", "ROCHES:1", "count", 1)));
        old.save(caps.toFile());
        String original = Files.readString(caps);
        manager = new MerchantManager(plugin);

        open();
        player.simulateInventoryClick(0);
        server.getScheduler().performOneTick();
        InventoryView previous = player.getOpenInventory();
        assertEquals(Material.STONE, previous.getTopInventory().getItem(0).getType());
        writeCatalog("""
                  - {in: SAND, out: GLASS, caps: {per_player_per_day: 1}}
                  - {in: COBBLESTONE, out: STONE}
                """);
        manager.onCommand(player, null, "marchand", new String[]{"reload"});
        player.getInventory().addItem(new ItemStack(Material.SAND, 3));
        player.getInventory().addItem(new ItemStack(Material.COBBLESTONE, 2));
        player.simulateInventoryClick(previous, 0);
        assertEquals(2, player.getInventory().getItem(1).getAmount());

        open();
        player.simulateInventoryClick(0);
        server.getScheduler().performOneTick();
        assertEquals(Material.GLASS, player.getOpenInventory().getTopInventory().getItem(0).getType());
        player.simulateInventoryClick(0);
        assertEquals(3, player.getInventory().getItem(0).getAmount());
        assertFalse(player.getInventory().contains(Material.GLASS));
        player.simulateInventoryClick(1);
        assertTrue(player.getInventory().contains(Material.STONE));

        manager.shutdown();
        manager = null;
        try (var files = Files.list(data)) {
            Path backup = files.filter(path -> path.getFileName().toString().contains(".legacy-"))
                    .findFirst().orElseThrow();
            assertEquals(original, Files.readString(backup));
        }
        assertEquals(2, YamlConfiguration.loadConfiguration(caps.toFile()).getInt("format-version"));
    }

    private void open() {
        assertTrue(manager.onCommand(player, null, "marchand", new String[]{"open"}));
    }

    private void writeCatalog(String offers) throws Exception {
        String catalog = """
                rules:
                  allow_outputs_as_inputs: false
                categories:
                  ROCHES:
                    icon: COBBLESTONE
                    offers:
                """;
        String indentedOffers = offers.indent(4);
        Files.writeString(data.resolve("marchand.yaml"), catalog + indentedOffers);
    }
}
