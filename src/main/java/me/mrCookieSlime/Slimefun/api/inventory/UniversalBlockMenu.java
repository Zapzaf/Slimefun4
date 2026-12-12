package me.mrCookieSlime.Slimefun.api.inventory;

import org.bukkit.configuration.file.YamlConfiguration;

import io.github.bakedlibs.dough.config.Config;
import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageWriteQueue;
import io.github.thebusybiscuit.slimefun4.storage.sql.InventorySerializer;

// This class will be deprecated, relocated and rewritten in a future version.
public class UniversalBlockMenu extends DirtyChestMenu {

    public UniversalBlockMenu(BlockMenuPreset preset) {
        super(preset);

        preset.clone(this);

        save();
    }

    public UniversalBlockMenu(BlockMenuPreset preset, Config cfg) {
        super(preset);

        for (int i = 0; i < 54; i++) {
            if (cfg.contains(String.valueOf(i))) {
                addItem(i, cfg.getItem(String.valueOf(i)));
            }
        }

        preset.clone(this);

        if (preset.getSize() > -1 && !preset.getPresetSlots().contains(preset.getSize() - 1) && cfg.contains(String.valueOf(preset.getSize() - 1))) {
            addItem(preset.getSize() - 1, cfg.getItem(String.valueOf(preset.getSize() - 1)));
        }

        this.getContents();
    }

    /**
     * Creates a {@link UniversalBlockMenu} with the contents that were saved in the block storage
     * database.
     *
     * @param preset
     *            The {@link BlockMenuPreset}
     * @param yaml
     *            The saved contents, as produced by {@link InventorySerializer}
     */
    public UniversalBlockMenu(BlockMenuPreset preset, YamlConfiguration yaml) {
        super(preset);

        for (int i = 0; i < 54; i++) {
            if (yaml.contains(String.valueOf(i))) {
                addItem(i, yaml.getItemStack(String.valueOf(i)));
            }
        }

        preset.clone(this);

        if (preset.getSize() > -1 && !preset.getPresetSlots().contains(preset.getSize() - 1) && yaml.contains(String.valueOf(preset.getSize() - 1))) {
            addItem(preset.getSize() - 1, yaml.getItemStack(String.valueOf(preset.getSize() - 1)));
        }

        this.getContents();
    }

    /**
     * Queues the contents of this {@link UniversalBlockMenu} to be written to the block storage
     * database, if it has unsaved changes. The snapshot is taken on the main thread: if this is called
     * from another thread, it is taken on the next tick.
     */
    public void save() {
        if (!isDirty()) {
            return;
        }

        MenuPersistence.runOnMainThread(this::saveNow);
    }

    private void saveNow() {
        BlockStorageWriteQueue writeQueue = MenuPersistence.getWriteQueue();

        if (!isDirty() || writeQueue == null) {
            return;
        }

        String contents = InventorySerializer.serializeMenu(this);
        writeQueue.queueUniversalInventoryUpsert(preset.getID(), contents);

        changes = 0;
    }

}
