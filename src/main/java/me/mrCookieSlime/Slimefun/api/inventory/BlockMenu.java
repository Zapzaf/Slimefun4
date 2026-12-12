package me.mrCookieSlime.Slimefun.api.inventory;

import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;

import io.github.bakedlibs.dough.config.Config;
import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageWriteQueue;
import io.github.thebusybiscuit.slimefun4.storage.sql.InventorySerializer;

import me.mrCookieSlime.Slimefun.api.BlockStorage;

// This class will be deprecated, relocated and rewritten in a future version.
public class BlockMenu extends DirtyChestMenu {

    private Location location;

    public BlockMenu(BlockMenuPreset preset, Location l) {
        super(preset);
        this.location = l;

        preset.clone(this);
        this.getContents();
    }

    public BlockMenu(BlockMenuPreset preset, Location l, Config cfg) {
        super(preset);
        this.location = l;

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
     * Creates a {@link BlockMenu} with the contents that were saved in the block storage database.
     *
     * @param preset
     *            The {@link BlockMenuPreset}
     * @param l
     *            The {@link Location} of the block
     * @param yaml
     *            The saved contents, as produced by {@link InventorySerializer}
     */
    public BlockMenu(BlockMenuPreset preset, Location l, YamlConfiguration yaml) {
        super(preset);
        this.location = l;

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
     * Queues the contents of this {@link BlockMenu} to be written to the block storage database, if it
     * has unsaved changes. The snapshot is taken on the main thread: if this is called from another
     * thread, it is taken on the next tick.
     *
     * @param l
     *            The {@link Location} to save the contents for
     */
    public void save(Location l) {
        if (!isDirty()) {
            return;
        }

        MenuPersistence.runOnMainThread(() -> saveNow(l));
    }

    private void saveNow(Location l) {
        BlockStorageWriteQueue writeQueue = MenuPersistence.getWriteQueue();

        if (!isDirty() || writeQueue == null) {
            return;
        }

        /*
         * Only the menu that BlockStorage holds at this location may be saved there. A menu whose block
         * was destroyed (e.g. before a deferred save ran, or while a player still had it open) would
         * otherwise bring its deleted contents back, and a new machine placed there would get them.
         */
        if (!BlockStorage.isInventoryAt(l, this)) {
            return;
        }

        String contents = InventorySerializer.serializeMenu(this);
        writeQueue.queueInventoryUpsert(MenuPersistence.toBlockKey(l), preset.getID(), contents);

        changes = 0;
    }

    public void move(Location l) {
        this.delete(this.location);
        this.location = l;
        this.preset.newInstance(this, l);

        // The contents were only saved for the old location
        markDirty();
        this.save(l);
    }

    /**
     * Reload this {@link BlockMenu} based on its {@link BlockMenuPreset}.
     */
    public void reload() {
        this.preset.clone(this);
    }

    public Block getBlock() {
        return location.getBlock();
    }

    public Location getLocation() {
        return location;
    }

    /**
     * This method drops the contents of this {@link BlockMenu} on the ground at the given
     * {@link Location}.
     *
     * @param l
     *            Where to drop these items
     * @param slots
     *            The slots of items that should be dropped
     */
    public void dropItems(Location l, int... slots) {
        for (int slot : slots) {
            ItemStack item = getItemInSlot(slot);

            if (item != null) {
                l.getWorld().dropItemNaturally(l, item);
                replaceExistingItem(slot, null);
            }
        }
    }

    /**
     * Queues the removal of the saved contents for the given {@link Location} from the block storage
     * database.
     *
     * @param l
     *            The {@link Location}
     */
    public void delete(Location l) {
        BlockStorageWriteQueue writeQueue = MenuPersistence.getWriteQueue();

        if (writeQueue != null) {
            writeQueue.queueInventoryDelete(MenuPersistence.toBlockKey(l));
        }
    }
}
