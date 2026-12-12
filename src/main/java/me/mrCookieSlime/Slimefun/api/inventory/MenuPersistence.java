package me.mrCookieSlime.Slimefun.api.inventory;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.plugin.IllegalPluginAccessException;

import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageRecords.BlockKey;
import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageWriteQueue;

/**
 * Internal helpers to persist {@link BlockMenu} and {@link UniversalBlockMenu} contents through the
 * {@link BlockStorageWriteQueue}.
 */
final class MenuPersistence {

    private MenuPersistence() {}

    @Nullable
    static BlockStorageWriteQueue getWriteQueue() {
        return Slimefun.instance() == null ? null : Slimefun.getBlockStorageWriteQueue();
    }

    @Nonnull
    static BlockKey toBlockKey(@Nonnull Location l) {
        return new BlockKey(l.getWorld().getName(), l.getBlockX(), l.getBlockY(), l.getBlockZ());
    }

    /**
     * Items may only be read on the main thread, so inventory snapshots are taken there. Called from
     * another thread (e.g. the async ticker moving a block), the task runs on the next tick instead.
     * If that is not possible (unit tests, Slimefun disabled), it runs right away.
     *
     * @param task
     *            The task that serializes the inventory
     */
    static void runOnMainThread(@Nonnull Runnable task) {
        Slimefun plugin = Slimefun.instance();

        if (plugin == null || plugin.isUnitTest() || !plugin.isEnabled() || Bukkit.isPrimaryThread()) {
            task.run();
            return;
        }

        try {
            Bukkit.getScheduler().runTask(plugin, task);
        } catch (IllegalPluginAccessException x) {
            // Slimefun was disabled in the meantime
            task.run();
        }
    }
}
