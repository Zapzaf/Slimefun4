package io.github.thebusybiscuit.slimefun4.core.services.worlds;

import java.io.File;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.annotation.Nonnull;

import org.bukkit.configuration.file.YamlConfiguration;

/**
 * An immutable snapshot of {@code world-settings/worlds.yml}, which decides in which worlds
 * Slimefun works at all: a whitelist, or (only if the whitelist is off) a blacklist.
 */
public final class WorldsFile {

    /**
     * The content written when {@code worlds.yml} does not exist yet.
     */
    public static final String DEFAULT_CONTENT = """
        # In which worlds Slimefun works at all.
        #
        # whitelist: if enable is true, Slimefun only works in the worlds listed here.
        #            The blacklist is then ignored.
        # blacklist: only used if the whitelist is off. Slimefun works in every world
        #            except the worlds listed here.
        # If both are off, Slimefun works in every world.
        #
        # In a world where Slimefun is off, Slimefun items, tools, machines, effects and the guide
        # do not work. Vanilla enchantments and item properties (Unbreaking, Unbreakable, ...) and
        # Soulbound are never affected. Use '/sf worlds reload' to apply changes.

        whitelist:
          enable: true
          worlds:
            - world
            - world_nether
            - world_end

        blacklist:
          enable: false
          worlds:
            - disabled_world

        # Slimefun item IDs that keep working, including their effects and abilities,
        # in worlds where Slimefun is off (e.g. dungeon instances). A world's own
        # disabled-items, disabled-addons and disabled-effects still apply to them.
        # Vanilla items (e.g. COOKED_BEEF, GOLDEN_APPLE) are never blocked by Slimefun,
        # so they don't need to be listed here.
        whitelist-items:
          - BEEF_JERKY
          - MONSTER_JERKY
          - DIET_COOKIE
          - FORTUNE_COOKIE
          - APPLE_JUICE
          - CARROT_JUICE
          - MELON_JUICE
          - PUMPKIN_JUICE
          - SWEET_BERRY_JUICE
          - GLOW_BERRY_JUICE
          - GOLDEN_APPLE_JUICE
          - COOLER
          - RAG
          - BANDAGE
          - SPLINT
          - MEDICINE
          - VITAMINS
        """;

    public enum Mode {
        ALL, WHITELIST, BLACKLIST
    }

    private static final WorldsFile ALLOW_ALL = new WorldsFile(Mode.ALL, Collections.emptySet(), Collections.emptySet());

    private final Mode mode;
    private final Set<String> worlds;
    private final Set<String> whitelistedItems;

    private WorldsFile(@Nonnull Mode mode, @Nonnull Set<String> worlds, @Nonnull Set<String> whitelistedItems) {
        this.mode = mode;
        this.worlds = Collections.unmodifiableSet(worlds);
        this.whitelistedItems = Collections.unmodifiableSet(whitelistedItems);
    }

    @Nonnull
    public static WorldsFile allowAll() {
        return ALLOW_ALL;
    }

    /**
     * Reads the given file. A file that can't be read counts as "both modes off",
     * so a broken file never switches Slimefun off.
     */
    @Nonnull
    public static WorldsFile load(@Nonnull File file, @Nonnull Logger logger) {
        YamlConfiguration yaml = new YamlConfiguration();

        try {
            yaml.load(file);
        } catch (Exception x) {
            logger.log(Level.WARNING, "world-settings/worlds.yml could not be read, so Slimefun works in every world until it is fixed: " + x.getMessage());
            return ALLOW_ALL;
        }

        Set<String> items = readItems(yaml, logger);
        boolean whitelist = readEnable(yaml, "whitelist", logger);
        boolean blacklist = readEnable(yaml, "blacklist", logger);

        if (whitelist) {
            if (blacklist) {
                logger.log(Level.WARNING, "world-settings/worlds.yml: both whitelist and blacklist are enabled. The whitelist is used and the blacklist is ignored.");
            }

            Set<String> names = readWorlds(yaml, "whitelist");

            if (names.isEmpty()) {
                logger.log(Level.WARNING, "world-settings/worlds.yml: the whitelist is enabled but lists no worlds, so Slimefun is off in every world.");
            }

            return new WorldsFile(Mode.WHITELIST, names, items);
        } else if (blacklist) {
            return new WorldsFile(Mode.BLACKLIST, readWorlds(yaml, "blacklist"), items);
        } else {
            return new WorldsFile(Mode.ALL, Collections.emptySet(), items);
        }
    }

    private static boolean readEnable(YamlConfiguration yaml, String section, Logger logger) {
        Object raw = yaml.get(section + ".enable");

        if (raw == null || raw instanceof Boolean) {
            return Boolean.TRUE.equals(raw);
        }

        String value = String.valueOf(raw).trim();

        if (value.equalsIgnoreCase("true")) {
            return true;
        } else if (value.equalsIgnoreCase("false")) {
            return false;
        }

        logger.log(Level.WARNING, "world-settings/worlds.yml: invalid value for '" + section + ".enable' (" + raw + "), expected true or false. The " + section + " is treated as off.");
        return false;
    }

    private static Set<String> readItems(YamlConfiguration yaml, Logger logger) {
        Object raw = yaml.get("whitelist-items");
        Set<String> ids = new LinkedHashSet<>();

        if (raw == null) {
            return ids;
        } else if (!(raw instanceof List)) {
            logger.log(Level.WARNING, "world-settings/worlds.yml: 'whitelist-items' must be a list, e.g. [BANDAGE, SPLINT]. It is ignored.");
            return ids;
        }

        for (String id : yaml.getStringList("whitelist-items")) {
            if (id != null && !id.isBlank()) {
                ids.add(id.trim().toUpperCase(Locale.ROOT));
            }
        }

        return ids;
    }

    private static Set<String> readWorlds(YamlConfiguration yaml, String section) {
        List<String> list = yaml.getStringList(section + ".worlds");
        Set<String> names = new LinkedHashSet<>();

        for (String name : list) {
            if (name != null && !name.isBlank()) {
                names.add(name.trim().toLowerCase(Locale.ROOT));
            }
        }

        return names;
    }

    @Nonnull
    public Mode getMode() {
        return mode;
    }

    /**
     * @return Whether Slimefun works in the world with this name (case-insensitive)
     */
    public boolean allows(@Nonnull String worldName) {
        return switch (mode) {
            case WHITELIST -> worlds.contains(worldName.toLowerCase(Locale.ROOT));
            case BLACKLIST -> !worlds.contains(worldName.toLowerCase(Locale.ROOT));
            default -> true;
        };
    }

    /**
     * @return Whether the Slimefun item with this ID keeps working in worlds where Slimefun is off
     */
    public boolean isItemWhitelisted(@Nonnull String itemId) {
        return whitelistedItems.contains(itemId.toUpperCase(Locale.ROOT));
    }

    @Nonnull
    public Set<String> getWhitelistedItems() {
        return whitelistedItems;
    }

    /**
     * @return A short description for the console, e.g. {@code whitelist (world, world_nether)}
     */
    @Nonnull
    public String describe() {
        return switch (mode) {
            case WHITELIST -> "whitelist, Slimefun only works in: " + String.join(", ", worlds);
            case BLACKLIST -> "blacklist, Slimefun is off in: " + String.join(", ", worlds);
            default -> "Slimefun works in every world";
        };
    }
}
