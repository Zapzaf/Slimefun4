package io.github.thebusybiscuit.slimefun4.api.worlds;

import java.util.Locale;
import java.util.Optional;

import javax.annotation.Nonnull;

/**
 * The kinds of Slimefun effects that can be switched off per world.
 */
public enum SlimefunEffect {

    /** Radiation exposure, damage and symptoms. */
    RADIATION,

    /** Potion effects from Slimefun armor. */
    ARMOR_EFFECTS,

    /** Talisman triggers. */
    TALISMANS,

    /** Potion effects and healing from Slimefun food, juices and medicine. */
    CONSUMABLE_EFFECTS;

    /**
     * Parses an effect by name, ignoring case and surrounding whitespace.
     *
     * @param name
     *            The name of the effect
     *
     * @return The matching effect, or an empty {@link Optional}
     */
    @Nonnull
    public static Optional<SlimefunEffect> parse(String name) {
        if (name == null) {
            return Optional.empty();
        }

        String normalized = name.trim().toUpperCase(Locale.ROOT);

        for (SlimefunEffect effect : values()) {
            if (effect.name().equals(normalized)) {
                return Optional.of(effect);
            }
        }

        return Optional.empty();
    }
}
