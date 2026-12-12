package io.github.thebusybiscuit.slimefun4.core.commands;

import java.io.File;
import java.nio.file.Files;

import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.test.TestUtilities;

import be.seeseemelk.mockbukkit.MockBukkit;
import be.seeseemelk.mockbukkit.ServerMock;
import be.seeseemelk.mockbukkit.entity.PlayerMock;

class TestWorldsCommand {

    private static ServerMock server;
    private static Slimefun plugin;
    private static SlimefunItem item;
    private static World world;

    @BeforeAll
    static void load() {
        server = MockBukkit.mock();
        plugin = MockBukkit.load(Slimefun.class);
        item = TestUtilities.mockSlimefunItem(plugin, "WORLDS_CMD_ITEM", new ItemStack(Material.BOOK));
        item.register(plugin);
        world = server.addSimpleWorld("worlds_cmd_world");
    }

    @AfterAll
    static void unload() {
        MockBukkit.unmock();
    }

    private void disableItemInFile() throws Exception {
        File file = new File(new File(plugin.getDataFolder(), "world-settings"), world.getName() + ".yml");
        file.getParentFile().mkdirs();
        Files.writeString(file.toPath(), "disabled-items: [WORLDS_CMD_ITEM]\n");
    }

    private static String drain(PlayerMock player) {
        StringBuilder all = new StringBuilder();
        String line;

        while ((line = player.nextMessage()) != null) {
            all.append(line).append('\n');
        }

        return all.toString();
    }

    @Test
    void reloadRequiresPermission() throws Exception {
        new File(new File(plugin.getDataFolder(), "world-settings"), world.getName() + ".yml").delete();
        Slimefun.getWorldSettingsService().reload();
        Assertions.assertTrue(Slimefun.getWorldSettingsService().isEnabled(world, item));
        disableItemInFile();

        PlayerMock player = server.addPlayer();
        player.setOp(false);
        server.execute("slimefun", player, "worlds", "reload");

        String output = drain(player);
        // Message texts are not resolved in unit tests, but the no-permission message is sent (and no help screen shown)
        Assertions.assertTrue(output.contains("No language present"), output);
        Assertions.assertFalse(output.contains("/sf help"), output);
        Assertions.assertTrue(Slimefun.getWorldSettingsService().isEnabled(world, item), "nothing was reloaded");
    }

    @Test
    void reloadReportsWorldCount() throws Exception {
        new File(new File(plugin.getDataFolder(), "world-settings"), world.getName() + ".yml").delete();
        Slimefun.getWorldSettingsService().reload();
        Assertions.assertTrue(Slimefun.getWorldSettingsService().isEnabled(world, item));
        disableItemInFile();

        PlayerMock player = server.addPlayer();
        player.setOp(true);
        server.execute("slimefun", player, "worlds", "reload");

        String output = drain(player);
        // The "%worlds%" message is not sent in unit tests (see SlimefunLocalization), so check the effect and the count
        Assertions.assertFalse(output.contains("/sf help"), output);
        Assertions.assertFalse(Slimefun.getWorldSettingsService().isEnabled(world, item));
        Assertions.assertEquals(server.getWorlds().size(), Slimefun.getWorldSettingsService().reload());
    }

    @Test
    void missingArgumentShowsUsage() {
        PlayerMock player = server.addPlayer();
        player.setOp(true);
        server.execute("slimefun", player, "worlds");

        String output = drain(player);
        Assertions.assertTrue(output.contains("No language present"), output);
        Assertions.assertFalse(output.contains("/sf help"), output);
    }
}
