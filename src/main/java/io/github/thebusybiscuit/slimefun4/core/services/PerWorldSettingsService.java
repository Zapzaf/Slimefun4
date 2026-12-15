package io.github.thebusybiscuit.slimefun4.core.services;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

import javax.annotation.Nonnull;

import org.apache.commons.lang.Validate;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;

import io.github.bakedlibs.dough.config.Config;
import io.github.thebusybiscuit.slimefun4.api.MinecraftVersion;
import io.github.thebusybiscuit.slimefun4.api.SlimefunAddon;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.worlds.SlimefunEffect;
import io.github.thebusybiscuit.slimefun4.core.services.worlds.WorldSettings;
import io.github.thebusybiscuit.slimefun4.core.services.worlds.WorldsFile;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;

/**
 * This Service is responsible for disabling a {@link SlimefunItem} and Slimefun effects in a certain {@link World}.
 * Settings are kept as immutable {@link WorldSettings} snapshots, so they can be read from async threads
 * while a reload is running.
 * 
 * @author TheBusyBiscuit
 *
 */
public class PerWorldSettingsService {

    private static final String[] LIST_KEYS = { "disabled-items", "disabled-addons", "disabled-effects" };

    private final Slimefun plugin;
    private final Map<UUID, WorldSettings> settings = new ConcurrentHashMap<>();
    private volatile WorldsFile worldsFile;

    /** Lets tests exercise the file writing that is normally skipped during unit tests. */
    volatile boolean forceSaveOnLoad = false;

    public PerWorldSettingsService(@Nonnull Slimefun plugin) {
        this.plugin = plugin;
    }

    /**
     * This method will forcefully load all currently active Worlds to load up their settings.
     * 
     * @param worlds
     *            An {@link Iterable} of {@link World Worlds} to load
     */
    public void load(@Nonnull Iterable<World> worlds) {
        for (World world : worlds) {
            load(world);
        }

        warnUnknownWhitelistItems(getWorldsFileSettings());
    }

    /**
     * This method loads the given {@link World} if it was not loaded before.
     * 
     * @param world
     *            The {@link World} to load
     */
    public void load(@Nonnull World world) {
        Validate.notNull(world, "Cannot load a world that is null");
        get(world);
    }

    /**
     * This re-reads the settings file of every currently loaded {@link World}.
     * 
     * @return The amount of reloaded {@link World Worlds}
     */
    public int reload() {
        WorldsFile file = readWorldsFile();
        worldsFile = file;
        warnUnknownWhitelistItems(file);
        int count = 0;

        for (World world : Bukkit.getWorlds()) {
            settings.put(world.getUID(), readFromFile(world));
            count++;
        }

        return count;
    }

    /**
     * This method checks whether the given {@link SlimefunItem} is enabled in the given {@link World}.
     * 
     * @param world
     *            The {@link World} to check
     * @param item
     *            The {@link SlimefunItem} that should be checked
     * 
     * @return Whether the given {@link SlimefunItem} is enabled in that {@link World}
     */
    public boolean isEnabled(@Nonnull World world, @Nonnull SlimefunItem item) {
        Validate.notNull(world, "The world cannot be null");
        Validate.notNull(item, "The SlimefunItem cannot be null");

        WorldSettings snapshot = get(world);
        return !snapshot.isItemDisabled(item) && (isOn(world, snapshot) || isWhitelisted(item));
    }

    /**
     * This checks whether the given {@link SlimefunEffect} is enabled in the given {@link World}.
     * 
     * @param world
     *            The {@link World} to check
     * @param effect
     *            The {@link SlimefunEffect} to check
     * 
     * @return Whether the effect is enabled. This is always false if the {@link World} is disabled.
     */
    public boolean isEffectEnabled(@Nonnull World world, @Nonnull SlimefunEffect effect) {
        Validate.notNull(world, "The world cannot be null");
        Validate.notNull(effect, "The effect cannot be null");

        WorldSettings snapshot = get(world);
        return isOn(world, snapshot) && !snapshot.isEffectDisabled(effect);
    }

    /**
     * This checks whether the given {@link SlimefunEffect} of the given {@link SlimefunItem} works in the given
     * {@link World}. Unlike {@link #isEffectEnabled(World, SlimefunEffect)}, items listed in {@code whitelist-items}
     * of {@code worlds.yml} keep their effects in worlds where Slimefun is off.
     *
     * @param world
     *            The {@link World} to check
     * @param effect
     *            The {@link SlimefunEffect} to check
     * @param item
     *            The {@link SlimefunItem} that causes the effect
     *
     * @return Whether the effect of this item works in that {@link World}
     */
    public boolean isEffectEnabled(@Nonnull World world, @Nonnull SlimefunEffect effect, @Nonnull SlimefunItem item) {
        Validate.notNull(world, "The world cannot be null");
        Validate.notNull(effect, "The effect cannot be null");
        Validate.notNull(item, "The SlimefunItem cannot be null");

        WorldSettings snapshot = get(world);
        return !snapshot.isEffectDisabled(effect) && !snapshot.isItemDisabled(item) && (isOn(world, snapshot) || isWhitelisted(item));
    }

    /**
     * This method enables or disables the given {@link SlimefunItem} in the specified {@link World}.
     * 
     * @param world
     *            The {@link World} in which to disable or enable the given {@link SlimefunItem}
     * @param item
     *            The {@link SlimefunItem} to enable or disable
     * @param enabled
     *            Whether the given {@link SlimefunItem} should be enabled in that world
     */
    public void setEnabled(@Nonnull World world, @Nonnull SlimefunItem item, boolean enabled) {
        Validate.notNull(world, "The world cannot be null");
        Validate.notNull(item, "The SlimefunItem cannot be null");

        get(world);
        settings.computeIfPresent(world.getUID(), (id, current) -> current.withItemDisabled(item.getId(), !enabled));
    }

    /**
     * This method enables or disables the given {@link World}.
     * 
     * @param world
     *            The {@link World} to enable or disable
     * @param enabled
     *            Whether this {@link World} should be enabled or not
     */
    public void setEnabled(@Nonnull World world, boolean enabled) {
        Validate.notNull(world, "null is not a valid World");

        get(world);
        settings.computeIfPresent(world.getUID(), (id, current) -> current.withWorldEnabled(enabled));
    }

    /**
     * This checks whether the given {@link World} is enabled or not.
     * 
     * @param world
     *            The {@link World} to check
     * 
     * @return Whether this {@link World} is enabled
     */
    public boolean isWorldEnabled(@Nonnull World world) {
        Validate.notNull(world, "null is not a valid World");
        return isOn(world, get(world));
    }

    /**
     * This method checks whether the given {@link SlimefunAddon} is enabled in that {@link World}.
     * 
     * @param world
     *            The {@link World} to check
     * @param addon
     *            The {@link SlimefunAddon} to check
     * 
     * @return Whether this addon is enabled in that {@link World}
     */
    public boolean isAddonEnabled(@Nonnull World world, @Nonnull SlimefunAddon addon) {
        Validate.notNull(world, "World cannot be null");
        Validate.notNull(addon, "Addon cannot be null");

        WorldSettings snapshot = get(world);
        return isOn(world, snapshot) && !snapshot.isAddonDisabled(addon.getName());
    }

    /**
     * This will forcefully save the settings for that {@link World}.
     * This should only be called if you altered the settings while the {@link Server} was still running.
     * This writes to a {@link File} so it can be a heavy operation.
     * 
     * @param world
     *            The {@link World} to save
     */
    public void save(@Nonnull World world) {
        Validate.notNull(world, "Cannot save a World that does not exist");
        WorldSettings snapshot = get(world);

        Config config = getConfig(world);
        Set<String> ids = snapshot.getDisabledItemIds();

        // worlds.yml is the on/off switch now. A per-world "enabled" line is only written if it is needed
        if (!snapshot.isWorldEnabled() || config.contains("enabled")) {
            config.setValue("enabled", snapshot.isWorldEnabled());
        }

        Set<String> toWrite = new TreeSet<>(ids);
        toWrite.addAll(snapshot.getUnknownItemIds());
        config.setValue("disabled-items", new ArrayList<>(toWrite));

        // Legacy lines that are already present are kept and brought in line with the current state
        for (SlimefunItem item : Slimefun.getRegistry().getAllSlimefunItems()) {
            if (item != null) {
                String addon = item.getAddon().getName().toLowerCase(Locale.ROOT);
                String path = addon + '.' + item.getId();

                if (config.getConfiguration().contains(path)) {
                    config.setValue(path, !ids.contains(item.getId()));
                }

                String addonPath = addon + ".enabled";

                if (config.getConfiguration().contains(addonPath)) {
                    config.setValue(addonPath, !snapshot.isAddonDisabled(addon));
                }
            }
        }

        config.save();
    }

    private void warnUnknownWhitelistItems(@Nonnull WorldsFile file) {
        for (String id : file.getWhitelistedItems()) {
            // Vanilla item names are fine: Slimefun never blocks vanilla items
            if (SlimefunItem.getById(id) == null && Material.matchMaterial(id) == null) {
                plugin.getLogger().log(Level.WARNING, "world-settings/worlds.yml: unknown Slimefun item ID in whitelist-items: {0}", id);
            }
        }
    }

    private boolean isWhitelisted(@Nonnull SlimefunItem item) {
        return getWorldsFileSettings().isItemWhitelisted(item.getId());
    }

    private boolean isOn(@Nonnull World world, @Nonnull WorldSettings snapshot) {
        return getWorldsFileSettings().allows(world.getName()) && snapshot.isWorldEnabled();
    }

    @Nonnull
    private WorldsFile getWorldsFileSettings() {
        WorldsFile current = worldsFile;

        if (current == null) {
            synchronized (this) {
                current = worldsFile;

                if (current == null) {
                    current = readWorldsFile();
                    worldsFile = current;
                }
            }
        }

        return current;
    }

    @Nonnull
    private WorldsFile readWorldsFile() {
        File file = getWorldsFile();

        if (!file.exists()) {
            // We don't actually wanna write to disk during a Unit test
            if (!forceSaveOnLoad && Slimefun.getMinecraftVersion() == MinecraftVersion.UNIT_TEST) {
                return WorldsFile.allowAll();
            }

            try {
                file.getParentFile().mkdirs();
                Files.writeString(file.toPath(), WorldsFile.DEFAULT_CONTENT);
            } catch (IOException x) {
                plugin.getLogger().log(Level.WARNING, x, () -> "Could not create " + file.getPath() + ", so Slimefun works in every world");
                return WorldsFile.allowAll();
            }
        }

        WorldsFile result = WorldsFile.load(file, plugin.getLogger());
        plugin.getLogger().log(Level.INFO, "World settings (world-settings/worlds.yml): {0}", result.describe());
        return result;
    }

    @Nonnull
    File getWorldsFile() {
        return new File(plugin.getDataFolder(), "world-settings/worlds.yml");
    }

    @Nonnull
    private WorldSettings get(@Nonnull World world) {
        return settings.computeIfAbsent(world.getUID(), id -> readFromFile(world));
    }

    @Nonnull
    private WorldSettings readFromFile(@Nonnull World world) {
        Config config = getConfig(world);
        boolean isNew = !getFile(world).exists();
        boolean missingKey = false;

        for (String key : LIST_KEYS) {
            missingKey |= !config.contains(key);
        }

        config.getConfiguration().options().header("This file is used to disable things in the world '" + world.getName() + "'.\nWhether Slimefun works in this world at all is set in worlds.yml (whitelist / blacklist).\n\ndisabled-items: Slimefun item IDs that are disabled here, e.g. [JETPACK, NUCLEAR_REACTOR]\ndisabled-addons: addon names whose items are all disabled here, e.g. [ExoticGarden]\ndisabled-effects: any of RADIATION, ARMOR_EFFECTS, TALISMANS, CONSUMABLE_EFFECTS\n\nDisabled items are hidden from the Slimefun Guide, cannot be used or placed,\nand placed machines of these items are paused. Use '/sf worlds reload' to apply changes.");
        config.getConfiguration().options().copyHeader(true);

        WorldSettings result = WorldSettings.fromConfig(config, world.getName(), Slimefun.getRegistry().getAllSlimefunItems(), plugin.getLogger());

        // We don't actually wanna write to disk during a Unit test
        if ((isNew || missingKey) && (forceSaveOnLoad || Slimefun.getMinecraftVersion() != MinecraftVersion.UNIT_TEST)) {
            config.save();
        }

        return result;
    }

    @Nonnull
    File getFile(@Nonnull World world) {
        // A world called "worlds" must not share its file with worlds.yml
        String name = world.getName().equalsIgnoreCase("worlds") ? world.getName() + ".world" : world.getName();
        return new File(plugin.getDataFolder(), "world-settings/" + name + ".yml");
    }

    /**
     * This method returns the relevant {@link Config} for the given {@link World}
     * 
     * @param world
     *            Our {@link World}
     * 
     * @return The corresponding {@link Config}
     */
    @Nonnull
    private Config getConfig(@Nonnull World world) {
        Validate.notNull(world, "World cannot be null");
        return new Config(getFile(world));
    }

}
