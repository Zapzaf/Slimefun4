package io.github.thebusybiscuit.slimefun4.core.services.worlds;

import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.annotation.Nonnull;

import io.github.bakedlibs.dough.config.Config;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.worlds.SlimefunEffect;

/**
 * An immutable snapshot of the settings of one world file
 * ({@code world-settings/<world>.yml}).
 */
public final class WorldSettings {

    private static final WorldSettings ALL_ENABLED = new WorldSettings(true, Collections.emptySet(), Collections.emptySet(), Collections.emptySet(), EnumSet.noneOf(SlimefunEffect.class));

    private final boolean worldEnabled;
    private final Set<String> disabledItemIds;
    private final Set<String> disabledAddons;
    private final Set<SlimefunEffect> disabledEffects;
    private final Set<String> unknownItemIds;

    private WorldSettings(boolean worldEnabled, Set<String> disabledItemIds, Set<String> unknownItemIds, Set<String> disabledAddons, Set<SlimefunEffect> disabledEffects) {
        this.unknownItemIds = Collections.unmodifiableSet(unknownItemIds);
        this.worldEnabled = worldEnabled;
        this.disabledItemIds = Collections.unmodifiableSet(disabledItemIds);
        this.disabledAddons = Collections.unmodifiableSet(disabledAddons);
        this.disabledEffects = Collections.unmodifiableSet(disabledEffects);
    }

    @Nonnull
    public static WorldSettings allEnabled() {
        return ALL_ENABLED;
    }

    /**
     * Parses the given config. Missing keys are added with their defaults, but nothing is saved.
     */
    @Nonnull
    public static WorldSettings fromConfig(@Nonnull Config config, @Nonnull String worldName, @Nonnull Collection<SlimefunItem> items, @Nonnull Logger logger) {
        config.setDefaultValue("disabled-items", Collections.emptyList());
        config.setDefaultValue("disabled-addons", Collections.emptyList());
        config.setDefaultValue("disabled-effects", Collections.emptyList());

        String prefix = "world-settings/" + worldName + ".yml: ";
        Object rawEnabled = config.getConfiguration().get("enabled");

        // The on/off switch now lives in worlds.yml. An old "enabled: false" line still works.
        boolean enabled = rawEnabled == null || parseEnabled(rawEnabled, prefix, logger);

        if (!enabled) {
            logger.log(Level.WARNING, prefix + "'enabled: false' switches Slimefun off in this world. Please list the world in worlds.yml (whitelist or blacklist) instead and remove this line.");
        }
        Set<String> warned = new HashSet<>();

        Set<String> knownIds = new HashSet<>();
        Set<String> knownAddons = new HashSet<>();
        Set<String> itemIds = new LinkedHashSet<>();
        Set<String> unknownIds = new LinkedHashSet<>();
        Set<String> addons = new LinkedHashSet<>();
        Set<SlimefunEffect> effects = EnumSet.noneOf(SlimefunEffect.class);

        for (SlimefunItem item : items) {
            if (item != null) {
                knownIds.add(item.getId());
                knownAddons.add(item.getAddon().getName().toLowerCase(Locale.ROOT));
            }
        }

        for (String raw : readList(config, "disabled-items", prefix, logger)) {
            String id = raw.trim().toUpperCase(Locale.ROOT);

            if (knownIds.contains(id)) {
                itemIds.add(id);
            } else {
                unknownIds.add(id);
                warnUnknown(warned, "item ID", "disabled-items", id, raw, prefix, logger);
            }
        }

        for (String raw : readList(config, "disabled-addons", prefix, logger)) {
            String addon = raw.trim().toLowerCase(Locale.ROOT);

            if (knownAddons.contains(addon)) {
                addons.add(addon);
            } else {
                warnUnknown(warned, "addon", "disabled-addons", addon, raw, prefix, logger);
            }
        }

        for (String raw : readList(config, "disabled-effects", prefix, logger)) {
            Optional<SlimefunEffect> effect = SlimefunEffect.parse(raw);

            if (effect.isPresent()) {
                effects.add(effect.get());
            } else {
                warnUnknown(warned, "effect", "disabled-effects", raw.trim().toUpperCase(Locale.ROOT), raw, prefix, logger);
            }
        }

        // Legacy format: <addon>.<ITEM_ID>: false and <addon>.enabled: false
        for (SlimefunItem item : items) {
            if (item != null) {
                String addon = item.getAddon().getName().toLowerCase(Locale.ROOT);

                if (Boolean.FALSE.equals(config.getConfiguration().get(addon + ".enabled"))) {
                    addons.add(addon);
                }

                if (Boolean.FALSE.equals(config.getConfiguration().get(addon + '.' + item.getId()))) {
                    itemIds.add(item.getId());
                }
            }
        }

        return new WorldSettings(enabled, itemIds, unknownIds, addons, effects);
    }

    private static boolean parseEnabled(Object raw, String prefix, Logger logger) {
        if (raw instanceof Boolean) {
            return (Boolean) raw;
        }

        if (raw instanceof String) {
            String value = ((String) raw).trim();

            if (value.equalsIgnoreCase("true")) {
                return true;
            } else if (value.equalsIgnoreCase("false")) {
                return false;
            }
        }

        // Never silently disable a world because of a typo
        logger.log(Level.WARNING, prefix + "invalid value for 'enabled' (" + raw + "), expected true or false. The world stays enabled.");
        return true;
    }

    private static List<String> readList(Config config, String key, String prefix, Logger logger) {
        Object raw = config.getConfiguration().get(key);

        if (raw != null && !(raw instanceof List)) {
            logger.log(Level.WARNING, prefix + "'" + key + "' must be a list, e.g. [A, B]. It is ignored.");
            return Collections.emptyList();
        }

        return config.getStringList(key);
    }

    private static void warnUnknown(Set<String> warned, String kind, String key, String normalized, String raw, String prefix, Logger logger) {
        if (warned.add(key + ':' + normalized)) {
            logger.log(Level.WARNING, prefix + "unknown " + kind + " in " + key + ": " + raw);
        }
    }

    /**
     * Returns a copy of this snapshot in which the given item is (not) disabled.
     */
    @Nonnull
    public WorldSettings withItemDisabled(@Nonnull String itemId, boolean disabled) {
        Set<String> ids = new LinkedHashSet<>(disabledItemIds);
        Set<String> unknown = new LinkedHashSet<>(unknownItemIds);

        if (disabled) {
            ids.add(itemId);
        } else {
            ids.remove(itemId);
            unknown.remove(itemId);
        }

        return new WorldSettings(worldEnabled, ids, unknown, new LinkedHashSet<>(disabledAddons), copyEffects());
    }

    /**
     * Returns a copy of this snapshot with the given world state.
     */
    @Nonnull
    public WorldSettings withWorldEnabled(boolean enabled) {
        return new WorldSettings(enabled, new LinkedHashSet<>(disabledItemIds), new LinkedHashSet<>(unknownItemIds), new LinkedHashSet<>(disabledAddons), copyEffects());
    }

    private Set<SlimefunEffect> copyEffects() {
        Set<SlimefunEffect> copy = EnumSet.noneOf(SlimefunEffect.class);
        copy.addAll(disabledEffects);
        return copy;
    }

    public boolean isWorldEnabled() {
        return worldEnabled;
    }

    public boolean isItemDisabled(@Nonnull SlimefunItem item) {
        return disabledItemIds.contains(item.getId()) || isAddonDisabled(item.getAddon().getName());
    }

    public boolean isAddonDisabled(@Nonnull String addonName) {
        return disabledAddons.contains(addonName.toLowerCase(Locale.ROOT));
    }

    public boolean isEffectDisabled(@Nonnull SlimefunEffect effect) {
        return disabledEffects.contains(effect);
    }

    @Nonnull
    public Set<String> getUnknownItemIds() {
        return unknownItemIds;
    }

    @Nonnull
    public Set<String> getDisabledItemIds() {
        return disabledItemIds;
    }
}
