package io.github.thebusybiscuit.slimefun4.core.services;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.logging.Level;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import org.apache.commons.lang.Validate;

import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.storage.sql.SqlBlockStorageBackend;
import io.github.thebusybiscuit.slimefun4.storage.sql.SqlDialect;

/**
 * This Service creates a Backup of your Slimefun block data on every server shutdown.
 * <p>
 * With SQLite, the backup is a zip file with a consistent copy of the database ({@code blocks.db}),
 * made with {@code VACUUM INTO} while the database is open. A MySQL database is not backed up here:
 * use the tools of your MySQL server for that.
 *
 * @author TheBusyBiscuit
 *
 */
public class BackupService implements Runnable {

    /**
     * The maximum amount of backups to maintain
     */
    private static final int MAX_BACKUPS = 20;

    /**
     * The name of the database copy inside the zip file
     */
    private static final String DATABASE_ENTRY = "blocks.db";

    /**
     * Our {@link DateTimeFormatter} for formatting file names.
     */
    private final DateTimeFormatter format = DateTimeFormatter.ofPattern("yyyy-MM-dd-HH-mm", Locale.ROOT);

    /**
     * The directory in which to create the backups
     */
    private final File directory;

    /**
     * Creates a {@link BackupService} that saves its backups in {@code data-storage/Slimefun/block-backups}.
     */
    public BackupService() {
        this(new File("data-storage/Slimefun/block-backups"));
    }

    /**
     * Creates a {@link BackupService} that saves its backups in the given directory.
     *
     * @param directory
     *            The directory for the backups, created if it does not exist
     */
    public BackupService(@Nonnull File directory) {
        Validate.notNull(directory, "The backup directory cannot be null!");
        this.directory = directory;
    }

    /**
     * Creates a new backup of the block storage of the running Slimefun instance.
     *
     * @see #run(SqlBlockStorageBackend)
     */
    @Override
    public void run() {
        run(Slimefun.instance() == null ? null : Slimefun.getBlockStorageBackend());
    }

    /**
     * Creates a new backup of the block storage, deleting the oldest backups if there are too many.
     * Errors are logged, never thrown.
     *
     * @param backend
     *            The block storage backend, may be null if the block storage was never set up
     */
    public void run(@Nullable SqlBlockStorageBackend backend) {
        if (backend == null) {
            return;
        }

        if (backend.getDialect() != SqlDialect.SQLITE) {
            Slimefun.logger().log(Level.INFO, "Skipping the Slimefun block data backup: the block storage uses {0}, back up that database with your database tools", backend.getDialect());
            return;
        }

        if (!directory.isDirectory() && !directory.mkdirs()) {
            Slimefun.logger().log(Level.WARNING, "Could not create the backup directory: {0}", directory.getPath());
            return;
        }

        String name = format.format(LocalDateTime.now());
        File file = new File(directory, name + ".zip");

        if (file.exists()) {
            // A backup was already made this minute
            return;
        }

        File database = new File(directory, '.' + name + ".db.tmp");

        try {
            backend.createSqliteBackup(database);
            zip(database, file);
            Slimefun.logger().log(Level.INFO, "Backed up Slimefun data to: {0}", file.getName());
            purgeBackups();
        } catch (SQLException | IOException | RuntimeException x) {
            Slimefun.logger().log(Level.SEVERE, x, () -> "An Exception occurred while creating a backup for Slimefun " + Slimefun.getVersion());

            // Never leave a broken zip behind
            deleteQuietly(file);
        } finally {
            deleteQuietly(database);
        }
    }

    private void zip(@Nonnull File database, @Nonnull File file) throws IOException {
        try (OutputStream stream = Files.newOutputStream(file.toPath()); ZipOutputStream output = new ZipOutputStream(stream)) {
            output.putNextEntry(new ZipEntry(DATABASE_ENTRY));
            Files.copy(database.toPath(), output);
            output.closeEntry();
        }
    }

    private void deleteQuietly(@Nonnull File file) {
        try {
            Files.deleteIfExists(file.toPath());
        } catch (IOException x) {
            Slimefun.logger().log(Level.WARNING, "Could not delete {0}", file.getPath());
        }
    }

    /**
     * This method deletes the oldest backups, so that at most {@link #MAX_BACKUPS} remain.
     * Files that are not named like a backup are left alone.
     */
    private void purgeBackups() {
        File[] files = directory.listFiles();

        if (files == null) {
            return;
        }

        List<File> backups = new ArrayList<>();

        for (File file : files) {
            if (parseTimestamp(file) != null) {
                backups.add(file);
            }
        }

        // Newest first
        backups.sort(Comparator.comparing(this::parseTimestamp).reversed());

        for (int i = MAX_BACKUPS; i < backups.size(); i++) {
            try {
                Files.delete(backups.get(i).toPath());
            } catch (IOException e) {
                Slimefun.logger().log(Level.WARNING, "Could not delete an old backup", e);
            }
        }
    }

    @Nullable
    private LocalDateTime parseTimestamp(@Nonnull File file) {
        String name = file.getName();

        if (!file.isFile() || !name.endsWith(".zip")) {
            return null;
        }

        try {
            return LocalDateTime.parse(name.substring(0, name.length() - 4), format);
        } catch (DateTimeParseException x) {
            return null;
        }
    }

}
