package io.github.thebusybiscuit.slimefun4.storage.sql;

import java.util.HashMap;
import java.util.Map;

import javax.annotation.Nonnull;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;

import me.mrCookieSlime.Slimefun.api.inventory.DirtyChestMenu;

/**
 * Serializes inventory contents of {@link DirtyChestMenu}s into Bukkit {@link YamlConfiguration} strings
 * and back. This uses no NMS code. The layout ({@code preset} plus one key per slot) matches the legacy
 * {@code .sfi} files.
 * <p>
 * No items are copied: serialization must run on the thread that owns the items (the main thread). The
 * {@link String} produced there is the snapshot and is safe to hand
 * to other threads while the main thread keeps mutating the menu.
 */
public final class InventorySerializer {

    private static final int MAX_SLOTS = 54;

    private InventorySerializer() {}

    /**
     * Serializes the given preset id and slot contents. Null items are skipped.
     * <p>
     * Must be called on the thread that owns the items (the main thread). The returned String is an
     * immutable snapshot and is safe to hand to other threads.
     *
     * @param presetId
     *            The id of the preset
     * @param slots
     *            The items by slot
     *
     * @return The YAML representation
     */
    @Nonnull
    public static String serialize(@Nonnull String presetId, @Nonnull Map<Integer, ItemStack> slots) {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("preset", presetId);

        for (Map.Entry<Integer, ItemStack> entry : slots.entrySet()) {
            ItemStack item = entry.getValue();

            if (item != null) {
                yaml.set(String.valueOf(entry.getKey()), item);
            }
        }

        return yaml.saveToString();
    }

    /**
     * Serializes the inventory slots of the given menu. Must be called on the main thread.
     *
     * @param menu
     *            The menu to snapshot
     *
     * @return The YAML representation
     */
    @Nonnull
    public static String serializeMenu(@Nonnull DirtyChestMenu menu) {
        // To force CS-CoreLib to build the Inventory
        menu.getContents();

        Map<Integer, ItemStack> slots = new HashMap<>();

        for (int slot : menu.getPreset().getInventorySlots()) {
            ItemStack item = menu.getItemInSlot(slot);

            if (item != null) {
                slots.put(slot, item);
            }
        }

        return serialize(menu.getPreset().getID(), slots);
    }

    /**
     * Parses the given YAML contents.
     *
     * @param yamlContents
     *            The serialized contents
     *
     * @return The parsed {@link YamlConfiguration}
     *
     * @throws InvalidConfigurationException
     *             If the contents are not valid YAML
     */
    @Nonnull
    public static YamlConfiguration deserializeToYaml(@Nonnull String yamlContents) throws InvalidConfigurationException {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString(yamlContents);
        return yaml;
    }

    /**
     * Reads slots 0 to 53 only (higher slots are ignored). Absent slots are not part of the returned map.
     *
     * @param yamlContents
     *            The serialized contents
     *
     * @return The items by slot
     *
     * @throws InvalidConfigurationException
     *             If the contents are not valid YAML
     */
    @Nonnull
    public static Map<Integer, ItemStack> deserializeSlots(@Nonnull String yamlContents) throws InvalidConfigurationException {
        YamlConfiguration yaml = deserializeToYaml(yamlContents);
        Map<Integer, ItemStack> slots = new HashMap<>();

        for (int i = 0; i < MAX_SLOTS; i++) {
            ItemStack item = yaml.getItemStack(String.valueOf(i));

            if (item != null) {
                slots.put(i, item);
            }
        }

        return slots;
    }
}
