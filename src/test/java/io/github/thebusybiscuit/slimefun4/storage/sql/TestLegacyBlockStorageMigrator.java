package io.github.thebusybiscuit.slimefun4.storage.sql;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageRecords.BlockKey;
import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageRecords.InventoryRow;
import io.github.thebusybiscuit.slimefun4.storage.sql.LegacyBlockStorageMigrator.MigrationResult;

class TestLegacyBlockStorageMigrator {

    @TempDir
    File tempDir;

    private static class Capture extends Handler {

        final List<LogRecord> records = new ArrayList<>();

        @Override
        public void publish(LogRecord record) {
            records.add(record);
        }

        @Override
        public void flush() {}

        @Override
        public void close() {}

        long warnings() {
            return records.stream().filter(r -> r.getLevel().intValue() >= Level.WARNING.intValue()).count();
        }
    }

    private Capture capture(Logger logger) {
        logger.setUseParentHandlers(false);
        Capture capture = new Capture();
        logger.addHandler(capture);
        return capture;
    }

    private File write(File root, String path, String content) throws IOException {
        File file = new File(root, path);
        file.getParentFile().mkdirs();
        Files.writeString(file.toPath(), content, StandardCharsets.UTF_8);
        return file;
    }

    private SqlBlockStorageBackend backend() throws SQLException {
        return new SqlBlockStorageBackend(StorageConfig.sqlite(new File(tempDir, "db/blocks.db")));
    }

    private File root() {
        File root = new File(tempDir, "data-storage/Slimefun");
        root.mkdirs();
        return root;
    }

    private int backupCount(File root, String name) {
        File[] found = root.listFiles((dir, n) -> n.startsWith(name + ".legacy-backup-"));
        return found == null ? 0 : found.length;
    }

    @Test
    void migratesBlocksInventoriesUniversalAndChunksAndRenamesLegacyFolders() throws Exception {
        File root = root();
        write(root, "stored-blocks/world/SOLAR_GENERATOR.sfb", "'world;1;2;3': '{\"id\":\"SOLAR_GENERATOR\",\"energy-charge\":\"5\"}'\n'world;4;5;6': '{\"id\":\"SOLAR_GENERATOR\"}'\n'world;bad;5;6': '{\"id\":\"SOLAR_GENERATOR\"}'\n'garbage': '{}'\n");
        write(root, "stored-blocks/unloaded_world/CAPACITOR.sfb", "'unloaded_world;-10;64;20': '{\"id\":\"CAPACITOR\"}'\n");
        write(root, "stored-blocks/world/null.sfb", "'world;9;9;9': '{\"id\":\"X\"}'\n");
        write(root, "stored-inventories/world;1;2;3.sfi", "preset: SOLAR_GENERATOR\n'0': {}\n");
        write(root, "stored-inventories/world;4;5;6.sfi", "'0': {}\n");
        write(root, "universal-inventories/CARGO_STORAGE.sfi", "preset: CARGO_STORAGE\n");
        write(root, "stored-chunks/chunks.sfc", "'world;Chunk;1;-2': '{\"k\":\"v\"}'\n'world;Chunk;x;1': '{}'\n");

        Logger logger = Logger.getLogger("TestMigrator-full");
        Capture capture = capture(logger);

        try (SqlBlockStorageBackend backend = backend()) {
            LegacyBlockStorageMigrator migrator = new LegacyBlockStorageMigrator(backend, root, logger);
            MigrationResult result = migrator.migrateIfNeeded();

            Assertions.assertTrue(result.ran());
            Assertions.assertEquals(3, result.blocksMigrated());
            Assertions.assertEquals(2, result.inventoriesMigrated());
            Assertions.assertEquals(1, result.universalInventoriesMigrated());
            Assertions.assertEquals(1, result.chunksMigrated());
            Assertions.assertTrue(result.skippedEntries() >= 3);
            Assertions.assertTrue(capture.warnings() >= 3);

            Assertions.assertEquals(2, backend.loadBlocks("world").size());
            Assertions.assertEquals(1, backend.loadBlocks("unloaded_world").size());
            Assertions.assertEquals("CAPACITOR", backend.loadBlocks("unloaded_world").get(0).blockId());
            Assertions.assertEquals(1, backend.loadChunks("world").size());
            Assertions.assertEquals(1, backend.loadUniversalInventories().size());

            List<InventoryRow> inventories = backend.loadInventories("world");
            Assertions.assertEquals(2, inventories.size());
            InventoryRow fallback = inventories.stream().filter(r -> r.key().equals(new BlockKey("world", 4, 5, 6))).findFirst().orElseThrow();
            Assertions.assertEquals("SOLAR_GENERATOR", fallback.presetId());
            Assertions.assertTrue(fallback.yamlContents().contains("preset: SOLAR_GENERATOR"));

            Assertions.assertTrue(backend.getMetadata(LegacyBlockStorageMigrator.META_LEGACY_MIGRATED).isPresent());
            Assertions.assertNotEquals("fresh_install", backend.getMetadata(LegacyBlockStorageMigrator.META_LEGACY_MIGRATED).get());
        }

        for (String name : List.of("stored-blocks", "stored-inventories", "universal-inventories", "stored-chunks")) {
            Assertions.assertFalse(new File(root, name).exists(), name);
            Assertions.assertEquals(1, backupCount(root, name), name);
        }
    }

    @Test
    void corruptFileSkipsOnlyThatFile() throws Exception {
        File root = root();
        write(root, "stored-blocks/world/BROKEN.sfb", "key: [unclosed\n  - : :\n\t bad: {");
        write(root, "stored-blocks/world/GOOD.sfb", "'world;1;1;1': '{\"id\":\"GOOD\"}'\n");

        Logger logger = Logger.getLogger("TestMigrator-corrupt");
        Capture capture = capture(logger);

        try (SqlBlockStorageBackend backend = backend()) {
            MigrationResult result = new LegacyBlockStorageMigrator(backend, root, logger).migrateIfNeeded();
            Assertions.assertTrue(result.ran());
            Assertions.assertEquals(1, result.blocksMigrated());
            Assertions.assertTrue(result.skippedEntries() >= 1);
            Assertions.assertTrue(capture.warnings() >= 1);
            Assertions.assertEquals(1, backend.loadBlocks("world").size());
            Assertions.assertTrue(backend.getMetadata(LegacyBlockStorageMigrator.META_LEGACY_MIGRATED).isPresent());
        }
    }

    @Test
    void skipsMigrationWhenAlreadyMarkedMigrated() throws Exception {
        File root = root();
        write(root, "stored-blocks/world/GOOD.sfb", "'world;1;1;1': '{\"id\":\"GOOD\"}'\n");

        try (SqlBlockStorageBackend backend = backend()) {
            LegacyBlockStorageMigrator migrator = new LegacyBlockStorageMigrator(backend, root, Logger.getLogger("TestMigrator-twice"));
            Assertions.assertTrue(migrator.migrateIfNeeded().ran());

            write(root, "stored-blocks/world/AGAIN.sfb", "'world;2;2;2': '{\"id\":\"AGAIN\"}'\n");
            MigrationResult second = migrator.migrateIfNeeded();
            Assertions.assertFalse(second.ran());
            Assertions.assertEquals(1, backend.loadBlocks("world").size());
            Assertions.assertTrue(new File(root, "stored-blocks").exists());
        }
    }

    @Test
    void marksFreshInstallWithoutErrorsWhenNoLegacyFilesExist() throws Exception {
        File root = root();

        try (SqlBlockStorageBackend backend = backend()) {
            MigrationResult result = new LegacyBlockStorageMigrator(backend, root, Logger.getLogger("TestMigrator-fresh")).migrateIfNeeded();
            Assertions.assertFalse(result.ran());
            Assertions.assertEquals("fresh_install", backend.getMetadata(LegacyBlockStorageMigrator.META_LEGACY_MIGRATED).orElseThrow());
        }
    }
}
