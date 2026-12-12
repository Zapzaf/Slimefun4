package io.github.thebusybiscuit.slimefun4.core.services.worlds;

import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashSet;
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

    private static final WorldSettings ALL_ENABLED = new WorldSettings(true, Collections.emptySet(), Collections.emptySet(), EnumSet.noneOf(SlimefunEffect.class));

    private final boolean worldEnabled;
    private final Set<String> disabledItemIds;
    private final Set<String> disabledAddons;
    private final Set<SlimefunEffect> disabledEffects;

    private WorldSettings(boolean worldEnabled, Set<String> disabledItemIds, Set<String> disabledAddons, Set<SlimefunEffect> disabledEffects) {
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
        config.setDefaultValue("enabled", true);
        config.setDefaultValue("disabled-items", Collections.emptyList());
        config.setDefaultValue("disabled-addons", Collections.emptyList());
        config.setDefaultValue("disabled-effects", Collections.emptyList());

        boolean enabled = config.getBoolean("enabled");

        Set<String> knownIds = new HashSet<>();
        Set<String> knownAddons = new HashSet<>();
        Set<String> itemIds = new LinkedHashSet<>();
        Set<String> addons = new LinkedHashSet<>();
        Set<SlimefunEffect> effects = EnumSet.noneOf(SlimefunEffect.class);

        for (SlimefunItem item : items) {
            if (item != null) {
                knownIds.add(item.getId());
                knownAddons.add(item.getAddon().getName().toLowerCase(Locale.ROOT));
            }
        }

        for (String raw : config.getStringList("disabled-items")) {
            String id = raw.trim().toUpperCase(Locale.ROOT);

            if (knownIds.contains(id)) {
                itemIds.add(id);
            } else {
                logger.log(Level.WARNING, "world-settings/" + worldName + ".yml: unknown item ID in disabled-items: " + raw);
            }
        }

        for (String raw : config.getStringList("disabled-addons")) {
            String addon = raw.trim().toLowerCase(Locale.ROOT);

            if (knownAddons.contains(addon)) {
                addons.add(addon);
            } else {
                logger.log(Level.WARNING, "world-settings/" + worldName + ".yml: unknown addon in disabled-addons: " + raw);
            }
        }

        for (String raw : config.getStringList("disabled-effects")) {
            Optional<SlimefunEffect> effect = SlimefunEffect.parse(raw);

            if (effect.isPresent()) {
                effects.add(effect.get());
            } else {
                logger.log(Level.WARNING, "world-settings/" + worldName + ".yml: unknown effect in disabled-effects: " + raw);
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

        return new WorldSettings(enabled, itemIds, addons, effects);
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
    public Set<String> getDisabledItemIds() {
        return disabledItemIds;
    }
}
