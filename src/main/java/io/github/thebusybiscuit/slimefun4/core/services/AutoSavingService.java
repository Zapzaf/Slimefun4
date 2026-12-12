package io.github.thebusybiscuit.slimefun4.core.services;

import java.util.Iterator;
import java.util.logging.Level;

import javax.annotation.Nonnull;

import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.plugin.IllegalPluginAccessException;

import io.github.thebusybiscuit.slimefun4.api.player.PlayerProfile;
import io.github.thebusybiscuit.slimefun4.core.debug.Debug;
import io.github.thebusybiscuit.slimefun4.core.debug.TestCase;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageWriteQueue;

import me.mrCookieSlime.Slimefun.api.BlockStorage;

/**
 * This Service is responsible for automatically saving {@link Player} and {@link Block}
 * data.
 * 
 * @author TheBusyBiscuit
 *
 */
public class AutoSavingService {

    private int interval;

    /**
     * This method starts the {@link AutoSavingService} with the given interval.
     * 
     * @param plugin
     *            The current instance of Slimefun
     * @param interval
     *            The interval in which to run this task
     */
    public void start(@Nonnull Slimefun plugin, int interval) {
        this.interval = interval;

        plugin.getServer().getScheduler().runTaskTimerAsynchronously(plugin, this::saveAllPlayers, 2000L, interval * 60L * 20L);
        // Inventories are snapshotted on the main thread, the database is written asynchronously
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::saveAllBlocks, 2000L, interval * 60L * 20L);
    }

    /**
     * This method saves every {@link PlayerProfile} in memory and removes profiles
     * that were marked for deletion.
     */
    private void saveAllPlayers() {
        Iterator<PlayerProfile> iterator = PlayerProfile.iterator();
        int players = 0;

        Debug.log(TestCase.PLAYER_PROFILE_DATA, "Saving all players data");

        while (iterator.hasNext()) {
            PlayerProfile profile = iterator.next();

            if (profile.isDirty()) {
                players++;
                profile.save();

                Debug.log(TestCase.PLAYER_PROFILE_DATA, "Saved data for {} ({})",
                    profile.getPlayer() != null ? profile.getPlayer().getName() : "Unknown", profile.getUUID()
                );
            }

            // Remove the PlayerProfile from memory if the player has left the server (marked from removal)
            // and they're still not on the server
            // At this point, we've already saved their profile so we can safely remove it
            // without worry for having a data sync issue (e.g. data is changed but then we try to re-load older data)
            if (profile.isMarkedForDeletion() && profile.getPlayer() == null) {
                iterator.remove();

                Debug.log(TestCase.PLAYER_PROFILE_DATA, "Removed data from memory for {}",
                    profile.getUUID()
                );
            }
        }

        if (players > 0) {
            Slimefun.logger().log(Level.INFO, "Auto-saved all player data for {0} player(s)!", players);
        }
    }

    /**
     * This method saves the data of every {@link Block}: it queues the contents of every dirty
     * inventory (of all worlds and the universal inventories) and then writes everything that is
     * queued to the database, inventories included.
     * <p>
     * Call it on the main thread: the inventory snapshots are taken right away, while the database
     * is written on another thread.
     */
    public void saveAllBlocks() {
        Slimefun plugin = Slimefun.instance();
        BlockStorageWriteQueue writeQueue = plugin == null ? null : Slimefun.getBlockStorageWriteQueue();

        if (writeQueue == null) {
            return;
        }

        int inventories = BlockStorage.queueAllDirtyInventories();
        int changes = writeQueue.getPendingCount();

        if (changes == 0) {
            return;
        }

        Slimefun.logger().log(Level.INFO, "Auto-saving block data ({0} change(s), {1} inventories)... (Next auto-save: {2}m)", new Object[] { changes, inventories, interval });

        try {
            // Never block the main thread with database I/O
            plugin.getServer().getScheduler().runTaskAsynchronously(plugin, writeQueue::flushNow);
        } catch (IllegalPluginAccessException x) {
            // Slimefun is being disabled: its shutdown writes everything that is queued
        }
    }

}
