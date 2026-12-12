package io.github.thebusybiscuit.slimefun4.implementation.tasks.armor;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;

import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack;
import io.github.thebusybiscuit.slimefun4.api.player.PlayerProfile;
import io.github.thebusybiscuit.slimefun4.api.recipes.RecipeType;
import io.github.thebusybiscuit.slimefun4.core.attributes.Radioactivity;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.items.RadioactiveItem;
import io.github.thebusybiscuit.slimefun4.implementation.items.armor.SlimefunArmorPiece;
import io.github.thebusybiscuit.slimefun4.test.TestUtilities;
import io.github.thebusybiscuit.slimefun4.utils.RadiationUtils;

import be.seeseemelk.mockbukkit.MockBukkit;
import be.seeseemelk.mockbukkit.ServerMock;

class TestWorldEffectToggles {

    private static ServerMock server;
    private static Slimefun plugin;
    private static World worldA;
    private static World worldB;
    private static SlimefunItemStack uranium;
    private static SlimefunItemStack helmet;
    private static final PotionEffect[] EFFECTS = { new PotionEffect(PotionEffectType.SPEED, 50, 3) };

    @BeforeAll
    static void load() throws Exception {
        server = MockBukkit.mock();
        plugin = MockBukkit.load(Slimefun.class);
        worldA = server.addSimpleWorld("world_a");
        worldB = server.addSimpleWorld("world_b");

        File dir = new File(plugin.getDataFolder(), "world-settings");
        dir.mkdirs();
        Files.writeString(new File(dir, "world_a.yml").toPath(), "disabled-effects: [RADIATION, ARMOR_EFFECTS]\n");
        Files.writeString(new File(dir, "world_b.yml").toPath(), "enabled: true\n");
        Slimefun.getWorldSettingsService().reload();

        var group = TestUtilities.getItemGroup(plugin, "world_effect_test");
        uranium = new SlimefunItemStack("WORLD_EFFECT_URANIUM", Material.EMERALD, "&aDeadly");
        new RadioactiveItem(group, Radioactivity.VERY_DEADLY, uranium, RecipeType.NULL, new ItemStack[9]).register(plugin);

        helmet = new SlimefunItemStack("WORLD_EFFECT_HELMET", Material.IRON_HELMET, "&bHelmet");
        new SlimefunArmorPiece(group, helmet, RecipeType.NULL, new ItemStack[9], EFFECTS).register(plugin);
    }

    @AfterAll
    static void unload() {
        MockBukkit.unmock();
    }

    private Player playerIn(World world) throws InterruptedException {
        Player p = server.addPlayer();
        TestUtilities.awaitProfile(p);
        p.teleport(world.getSpawnLocation());
        return p;
    }

    private PlayerProfile profile(Player p) {
        return PlayerProfile.find(p).orElseThrow();
    }

    @Test
    void radiationOffMeansNoExposure() throws Exception {
        Player a = playerIn(worldA);
        Player b = playerIn(worldB);
        a.getInventory().setItemInMainHand(uranium.item().clone());
        b.getInventory().setItemInMainHand(uranium.item().clone());

        RadiationTask task = new RadiationTask();
        for (int i = 0; i < 3; i++) {
            task.onPlayerTick(a, profile(a));
            task.onPlayerTick(b, profile(b));
        }

        Assertions.assertEquals(0, RadiationUtils.getExposure(a));
        Assertions.assertTrue(RadiationUtils.getExposure(b) > 0);
    }

    @Test
    void radiationOffDecaysExistingExposure() throws Exception {
        Player a = playerIn(worldA);
        Player b = playerIn(worldB);
        a.getInventory().setItemInMainHand(uranium.item().clone());
        b.getInventory().setItemInMainHand(uranium.item().clone());
        RadiationUtils.addExposure(a, 5);
        RadiationUtils.addExposure(b, 5);

        RadiationTask task = new RadiationTask();
        task.onPlayerTick(a, profile(a));
        task.onPlayerTick(b, profile(b));

        Assertions.assertEquals(4, RadiationUtils.getExposure(a));
        Assertions.assertTrue(RadiationUtils.getExposure(b) > 5);
    }

    @Test
    void armorEffectsOffAppliesNoPotionEffects() throws Exception {
        Player a = playerIn(worldA);
        Player b = playerIn(worldB);
        a.getInventory().setHelmet(helmet.item().clone());
        b.getInventory().setHelmet(helmet.item().clone());

        SlimefunArmorTask task = new SlimefunArmorTask();
        task.onPlayerTick(a, profile(a));
        task.onPlayerTick(b, profile(b));
        // the task hands the effect over to the main thread
        server.getScheduler().performOneTick();

        Assertions.assertTrue(a.getActivePotionEffects().isEmpty());
        Assertions.assertTrue(b.getActivePotionEffects().containsAll(Arrays.asList(EFFECTS)));
    }
}
