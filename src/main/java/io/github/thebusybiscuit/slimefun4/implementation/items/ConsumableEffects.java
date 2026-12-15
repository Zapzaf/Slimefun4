package io.github.thebusybiscuit.slimefun4.implementation.items;

import javax.annotation.Nonnull;

import org.bukkit.entity.Player;

import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;

import io.github.thebusybiscuit.slimefun4.api.worlds.SlimefunEffect;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;

/**
 * This helper answers whether the Slimefun effects of consumable items (food, juices, medical supplies)
 * are enabled in the {@link org.bukkit.World} of a given {@link Player}.
 *
 * @see SlimefunEffect#CONSUMABLE_EFFECTS
 */
public final class ConsumableEffects {

    private ConsumableEffects() {}

    public static boolean areConsumableEffectsEnabled(@Nonnull Player p) {
        return Slimefun.getWorldSettingsService().isEffectEnabled(p.getWorld(), SlimefunEffect.CONSUMABLE_EFFECTS);
    }

    /**
     * Like {@link #areConsumableEffectsEnabled(Player)}, but items listed in {@code whitelist-items} of
     * {@code worlds.yml} keep their effects in worlds where Slimefun is off.
     */
    public static boolean areConsumableEffectsEnabled(@Nonnull Player p, @Nonnull SlimefunItem item) {
        return Slimefun.getWorldSettingsService().isEffectEnabled(p.getWorld(), SlimefunEffect.CONSUMABLE_EFFECTS, item);
    }
}
