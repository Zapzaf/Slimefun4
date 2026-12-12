package io.github.thebusybiscuit.slimefun4.implementation.tasks;

import java.util.concurrent.atomic.AtomicInteger;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import me.mrCookieSlime.CSCoreLibPlugin.Configuration.Config;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import me.mrCookieSlime.Slimefun.Objects.handlers.BlockTicker;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.test.TestUtilities;

import be.seeseemelk.mockbukkit.MockBukkit;
import be.seeseemelk.mockbukkit.ServerMock;
import me.mrCookieSlime.Slimefun.api.BlockStorage;

class TestPausedMachines {

    private static ServerMock server;
    private static Slimefun plugin;
    private static SlimefunItem machine;
    private static final AtomicInteger ticks = new AtomicInteger();

    @BeforeAll
    static void load() {
        server = MockBukkit.mock();
        plugin = MockBukkit.load(Slimefun.class);

        Slimefun.getCfg().setValue("URID.enable-tickers", true);
        machine = TestUtilities.mockSlimefunItem(plugin, "PAUSED_TEST_MACHINE", new ItemStack(Material.FURNACE));
        machine.addItemHandler(new BlockTicker() {

            @Override
            public boolean isSynchronized() {
                return false;
            }

            @Override
            public void tick(Block b, SlimefunItem item, Config data) {
                ticks.incrementAndGet();
            }
        });
        machine.register(plugin);
    }

    @AfterAll
    static void unload() {
        MockBukkit.unmock();
    }

    private Location placed;

    @AfterEach
    void removeMachine() {
        if (placed != null) {
            Slimefun.getTickerTask().disableTicker(placed);
            placed = null;
        }
    }

    private Location placeMachine(World world) {
        Location l = new Location(world, 3, 64, 3);
        BlockStorage.addBlockInfo(l, "id", machine.getId());
        BlockStorage.addBlockInfo(l, "energy-charge", "42");
        world.getChunkAt(l).load();
        Slimefun.getTickerTask().enableTicker(l);
        placed = l;
        return l;
    }

    @Test
    void pausedMachineDoesNotTick() {
        World world = TestUtilities.createWorld(server);
        Location l = placeMachine(world);

        ticks.set(0);
        Slimefun.getTickerTask().run();
        Assertions.assertEquals(1, ticks.get(), "an enabled machine ticks");

        Slimefun.getWorldSettingsService().setEnabled(world, machine, false);
        ticks.set(0);
        Slimefun.getTickerTask().run();

        Assertions.assertEquals(0, ticks.get());
        Assertions.assertEquals("42", BlockStorage.getLocationInfo(l).getString("energy-charge"));
        Assertions.assertEquals(machine.getId(), BlockStorage.getLocationInfo(l).getString("id"));

    }

    @Test
    void pausedMachineResumesAfterReEnable() {
        World world = TestUtilities.createWorld(server);
        Location l = placeMachine(world);

        Slimefun.getWorldSettingsService().setEnabled(world, machine, false);
        ticks.set(0);
        Slimefun.getTickerTask().run();
        Assertions.assertEquals(0, ticks.get());

        Slimefun.getWorldSettingsService().setEnabled(world, machine, true);
        Slimefun.getTickerTask().run();

        Assertions.assertEquals(1, ticks.get());
        Assertions.assertEquals("42", BlockStorage.getLocationInfo(l).getString("energy-charge"));

    }
}
