package io.github.thebusybiscuit.slimefun4.storage.sql;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.annotation.Nonnull;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;

import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageRecords.BlockKey;
import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageRecords.BlockRow;
import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageRecords.ChunkKey;
import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageRecords.ChunkRow;
import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageRecords.InventoryRow;

/**
 * One-time importer of the legacy flat-file block storage ({@code .sfb}, {@code .sfi}, {@code .sfc})
 * into the SQL backend. Legacy folders are never deleted: after a successful commit they are renamed
 * to {@code <name>.legacy-backup-<timestamp>}.
 *
 * <p>
 * Keys such as {@code world;x;y;z} are parsed directly, {@code Bukkit.getWorld(...)} is never called,
 * so worlds that are not currently loaded are migrated as well. Corrupt files or entries are logged
 * and skipped without aborting the rest of the migration.
 *
 * @author Slimefun contributors
 */
public class LegacyBlockStorageMigrator {

    public static final String META_LEGACY_MIGRATED = "legacy_migrated_at";

    private static final String FRESH_INSTALL = "fresh_install";
    private static final int BATCH_SIZE = 1000;
    private static final String[] LEGACY_FOLDERS = { "stored-blocks", "stored-inventories", "universal-inventories", "stored-chunks" };

    private final SqlBlockStorageBackend backend;
    private final File root;
    private final Logger logger;

    /** The outcome of a migration run. */
    public record MigrationResult(boolean ran, int blocksMigrated, int inventoriesMigrated, int universalInventoriesMigrated, int chunksMigrated, int skippedEntries) {}

    private static final class Counters {
        int blocks;
        int inventories;
        int universal;
        int chunks;
        int skipped;
    }

    public LegacyBlockStorageMigrator(@Nonnull SqlBlockStorageBackend backend, @Nonnull File dataStorageRoot, @Nonnull Logger logger) {
        this.backend = backend;
        this.root = dataStorageRoot;
        this.logger = logger;
    }

    public @Nonnull MigrationResult migrateIfNeeded() throws SQLException {
        if (backend.getMetadata(META_LEGACY_MIGRATED).isPresent()) {
            return new MigrationResult(false, 0, 0, 0, 0, 0);
        }

        List<File> existing = new ArrayList<>();
        for (String name : LEGACY_FOLDERS) {
            File folder = new File(root, name);
            if (hasFiles(folder)) {
                existing.add(folder);
            }
        }

        if (existing.isEmpty()) {
            backend.setMetadata(META_LEGACY_MIGRATED, FRESH_INSTALL);
            return new MigrationResult(false, 0, 0, 0, 0, 0);
        }

        logger.log(Level.INFO, "Migrating legacy Slimefun block storage to SQL...");
        Counters counters = new Counters();
        Map<BlockKey, String> migratedBlockIds = new HashMap<>();

        migrateBlocks(new File(root, "stored-blocks"), counters, migratedBlockIds);
        migrateInventories(new File(root, "stored-inventories"), counters, migratedBlockIds);
        migrateUniversalInventories(new File(root, "universal-inventories"), counters);
        migrateChunks(new File(root, "stored-chunks"), counters);

        // Only mark as migrated once every batch has been committed
        backend.setMetadata(META_LEGACY_MIGRATED, String.valueOf(System.currentTimeMillis()));

        String suffix = ".legacy-backup-" + System.currentTimeMillis();
        for (File folder : existing) {
            File target = new File(folder.getParentFile(), folder.getName() + suffix);
            try {
                Files.move(folder.toPath(), target.toPath());
            } catch (IOException | RuntimeException x) {
                logger.log(Level.WARNING, x, () -> "Could not rename legacy folder " + folder.getPath() + " to " + target.getName());
            }
        }

        logger.log(Level.INFO, "Legacy migration finished: {0} blocks, {1} inventories, {2} universal inventories, {3} chunks ({4} entries skipped)",
            new Object[] { counters.blocks, counters.inventories, counters.universal, counters.chunks, counters.skipped });

        return new MigrationResult(true, counters.blocks, counters.inventories, counters.universal, counters.chunks, counters.skipped);
    }

    private void migrateBlocks(File folder, Counters counters, Map<BlockKey, String> migratedBlockIds) throws SQLException {
        List<BlockRow> batch = new ArrayList<>();

        for (File file : sortedFiles(folder)) {
            File[] children = file.isDirectory() ? sortedFiles(file) : new File[] { file };

            for (File sfb : children) {
                String fileName = sfb.getName();

                if (!sfb.isFile() || !fileName.endsWith(".sfb")) {
                    continue;
                }

                if (fileName.equals("null.sfb")) {
                    logger.log(Level.WARNING, "Skipping file with corrupted blocks: {0}", sfb.getPath());
                    counters.skipped++;
                    continue;
                }

                String blockId = fileName.substring(0, fileName.length() - ".sfb".length());
                YamlConfiguration cfg = loadYaml(sfb, counters);

                if (cfg == null) {
                    continue;
                }

                for (String key : cfg.getKeys(false)) {
                    BlockKey blockKey = parseBlockKey(key);
                    String json = cfg.getString(key);

                    if (blockKey == null || !isJsonObjectWithId(json)) {
                        logger.log(Level.WARNING, "Skipping malformed block entry \"{0}\" in {1}", new Object[] { key, sfb.getPath() });
                        counters.skipped++;
                        continue;
                    }

                    if (migratedBlockIds.putIfAbsent(blockKey, blockId) != null) {
                        // Mirror the legacy loader: first entry wins for duplicate positions
                        counters.skipped++;
                        continue;
                    }

                    batch.add(new BlockRow(blockKey, blockId, json));
                    counters.blocks++;

                    if (batch.size() >= BATCH_SIZE) {
                        flushBlocks(batch);
                    }
                }
            }
        }

        flushBlocks(batch);
    }

    private void flushBlocks(List<BlockRow> batch) throws SQLException {
        if (!batch.isEmpty()) {
            backend.applyBatch(batch, List.of(), List.of(), List.of(), Map.of(), List.of(), List.of());
            batch.clear();
        }
    }

    private void migrateInventories(File folder, Counters counters, Map<BlockKey, String> migratedBlockIds) throws SQLException {
        List<InventoryRow> batch = new ArrayList<>();

        for (File file : sortedFiles(folder)) {
            String name = file.getName();

            if (!file.isFile() || !name.endsWith(".sfi")) {
                continue;
            }

            BlockKey key = parseBlockKey(name.substring(0, name.length() - ".sfi".length()));

            if (key == null) {
                logger.log(Level.WARNING, "Skipping inventory file with malformed name: {0}", file.getPath());
                counters.skipped++;
                continue;
            }

            YamlConfiguration cfg = loadYaml(file, counters);

            if (cfg == null) {
                continue;
            }

            String preset = cfg.getString("preset");

            if (preset == null || preset.isBlank()) {
                preset = migratedBlockIds.get(key);

                if (preset == null) {
                    logger.log(Level.WARNING, "Skipping inventory {0}: no preset and no migrated block at that position", file.getPath());
                    counters.skipped++;
                    continue;
                }

                cfg.set("preset", preset);
            }

            batch.add(new InventoryRow(key, preset, cfg.saveToString()));
            counters.inventories++;

            if (batch.size() >= BATCH_SIZE) {
                flushInventories(batch);
            }
        }

        flushInventories(batch);
    }

    private void flushInventories(List<InventoryRow> batch) throws SQLException {
        if (!batch.isEmpty()) {
            backend.applyBatch(List.of(), List.of(), batch, List.of(), Map.of(), List.of(), List.of());
            batch.clear();
        }
    }

    private void migrateUniversalInventories(File folder, Counters counters) throws SQLException {
        Map<String, String> batch = new LinkedHashMap<>();

        for (File file : sortedFiles(folder)) {
            String name = file.getName();

            if (!file.isFile() || !name.endsWith(".sfi")) {
                continue;
            }

            YamlConfiguration cfg = loadYaml(file, counters);

            if (cfg == null) {
                continue;
            }

            String presetId = name.substring(0, name.length() - ".sfi".length());
            String declared = cfg.getString("preset");

            if (declared == null || declared.isBlank()) {
                cfg.set("preset", presetId);
            }

            batch.put(declared == null || declared.isBlank() ? presetId : declared, cfg.saveToString());
            counters.universal++;

            if (batch.size() >= BATCH_SIZE) {
                backend.applyBatch(List.of(), List.of(), List.of(), List.of(), batch, List.of(), List.of());
                batch.clear();
            }
        }

        if (!batch.isEmpty()) {
            backend.applyBatch(List.of(), List.of(), List.of(), List.of(), batch, List.of(), List.of());
        }
    }

    private void migrateChunks(File folder, Counters counters) throws SQLException {
        File file = new File(folder, "chunks.sfc");

        if (!file.isFile()) {
            return;
        }

        YamlConfiguration cfg = loadYaml(file, counters);

        if (cfg == null) {
            return;
        }

        List<ChunkRow> batch = new ArrayList<>();

        for (String key : cfg.getKeys(false)) {
            ChunkKey chunkKey = parseChunkKey(key);
            String json = cfg.getString(key);

            if (chunkKey == null || !isJsonObject(json)) {
                logger.log(Level.WARNING, "Skipping malformed chunk entry \"{0}\" in {1}", new Object[] { key, file.getPath() });
                counters.skipped++;
                continue;
            }

            batch.add(new ChunkRow(chunkKey, json));
            counters.chunks++;

            if (batch.size() >= BATCH_SIZE) {
                backend.applyBatch(List.of(), List.of(), List.of(), List.of(), Map.of(), batch, List.of());
                batch.clear();
            }
        }

        if (!batch.isEmpty()) {
            backend.applyBatch(List.of(), List.of(), List.of(), List.of(), Map.of(), batch, List.of());
        }
    }

    private YamlConfiguration loadYaml(File file, Counters counters) {
        try {
            YamlConfiguration cfg = new YamlConfiguration();
            cfg.loadFromString(Files.readString(file.toPath(), StandardCharsets.UTF_8));
            return cfg;
        } catch (IOException | InvalidConfigurationException | RuntimeException x) {
            logger.log(Level.WARNING, x, () -> "Skipping unreadable legacy file " + file.getPath());
            counters.skipped++;
            return null;
        }
    }

    private static BlockKey parseBlockKey(String key) {
        String[] parts = key.split(";", -1);

        if (parts.length != 4 || parts[0].isEmpty()) {
            return null;
        }

        try {
            return new BlockKey(parts[0], Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), Integer.parseInt(parts[3]));
        } catch (NumberFormatException x) {
            return null;
        }
    }

    private static ChunkKey parseChunkKey(String key) {
        String[] parts = key.split(";", -1);

        if (parts.length != 4 || parts[0].isEmpty() || !parts[1].equals("Chunk")) {
            return null;
        }

        try {
            return new ChunkKey(parts[0], Integer.parseInt(parts[2]), Integer.parseInt(parts[3]));
        } catch (NumberFormatException x) {
            return null;
        }
    }

    private static boolean isJsonObject(String json) {
        if (json == null) {
            return false;
        }

        try {
            return JsonParser.parseString(json).isJsonObject();
        } catch (RuntimeException x) {
            return false;
        }
    }

    private static boolean isJsonObjectWithId(String json) {
        if (json == null) {
            return false;
        }

        try {
            JsonElement element = JsonParser.parseString(json);
            return element.isJsonObject() && element.getAsJsonObject().has("id");
        } catch (RuntimeException x) {
            return false;
        }
    }

    private static boolean hasFiles(File folder) {
        File[] children = folder.listFiles();

        if (children == null) {
            return false;
        }

        for (File child : children) {
            if (child.isFile() || hasFiles(child)) {
                return true;
            }
        }

        return false;
    }

    private static File[] sortedFiles(File folder) {
        File[] children = folder.listFiles();

        if (children == null) {
            return new File[0];
        }

        Arrays.sort(children, Comparator.comparing(File::getName));
        return children;
    }

}
