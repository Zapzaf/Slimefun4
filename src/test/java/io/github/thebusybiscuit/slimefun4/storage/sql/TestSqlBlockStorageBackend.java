package io.github.thebusybiscuit.slimefun4.storage.sql;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageRecords.BlockKey;
import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageRecords.BlockRow;
import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageRecords.ChunkKey;
import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageRecords.ChunkRow;
import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageRecords.InventoryRow;

class TestSqlBlockStorageBackend {

    @TempDir
    File tempDir;

    private void roundTrip(SqlBlockStorageBackend backend) throws SQLException {
        BlockKey a = new BlockKey("world", 1, 2, 3);
        BlockKey b = new BlockKey("world", -4, 70, 5);
        BlockKey other = new BlockKey("nether", 0, 0, 0);

        backend.applyBatch(
            List.of(new BlockRow(a, "ENERGY_REGULATOR", "{\"id\":\"ENERGY_REGULATOR\"}"), new BlockRow(b, "GPS", "{}"), new BlockRow(other, "X", "{}")),
            List.of(),
            List.of(new InventoryRow(a, "ENERGY_REGULATOR", "slots: {}")),
            List.of(),
            Map.of("UNIVERSAL_PRESET", "yaml-1"),
            List.of(new ChunkRow(new ChunkKey("world", 3, -3), "{\"k\":\"v\"}")),
            List.of()
        );

        Assertions.assertEquals(2, backend.loadBlocks("world").size());
        Assertions.assertEquals(1, backend.loadBlocks("nether").size());
        Assertions.assertEquals(List.of(new InventoryRow(a, "ENERGY_REGULATOR", "slots: {}")), backend.loadInventories("world"));
        Assertions.assertEquals(Map.of("UNIVERSAL_PRESET", "yaml-1"), backend.loadUniversalInventories());
        Assertions.assertEquals(List.of(new ChunkRow(new ChunkKey("world", 3, -3), "{\"k\":\"v\"}")), backend.loadChunks("world"));

        // upsert replaces, delete removes
        backend.applyBatch(
            List.of(new BlockRow(a, "CHANGED", "{\"n\":1}")),
            List.of(b),
            List.of(),
            List.of(a),
            Map.of("UNIVERSAL_PRESET", "yaml-2"),
            List.of(),
            List.of(new ChunkKey("world", 3, -3))
        );

        List<BlockRow> blocks = backend.loadBlocks("world");
        Assertions.assertEquals(List.of(new BlockRow(a, "CHANGED", "{\"n\":1}")), blocks);
        Assertions.assertTrue(backend.loadInventories("world").isEmpty());
        Assertions.assertEquals(Map.of("UNIVERSAL_PRESET", "yaml-2"), backend.loadUniversalInventories());
        Assertions.assertTrue(backend.loadChunks("world").isEmpty());

        Assertions.assertTrue(backend.getMetadata("migrated").isEmpty());
        backend.setMetadata("migrated", "yes");
        backend.setMetadata("migrated", "again");
        Assertions.assertEquals("again", backend.getMetadata("migrated").orElseThrow());
    }

    @Test
    void sqliteEnablesWalModeAndRoundTripsBlocksInventoriesChunksAndMetadata() throws Exception {
        File db = new File(tempDir, "nested/dir/blocks.db");

        try (SqlBlockStorageBackend backend = new SqlBlockStorageBackend(StorageConfig.sqlite(db))) {
            Assertions.assertEquals(SqlDialect.SQLITE, backend.getDialect());
            Assertions.assertEquals(db, backend.getSqliteFile().orElseThrow());
            Assertions.assertEquals("1", backend.getMetadata("schema_version").orElseThrow());

            try (Connection conn = backend.getConnection(); Statement st = conn.createStatement()) {
                try (ResultSet rs = st.executeQuery("PRAGMA journal_mode")) {
                    Assertions.assertTrue(rs.next());
                    Assertions.assertEquals("wal", rs.getString(1).toLowerCase());
                }
                try (ResultSet rs = st.executeQuery("PRAGMA synchronous")) {
                    Assertions.assertTrue(rs.next());
                    Assertions.assertEquals(1, rs.getInt(1)); // NORMAL
                }
                try (ResultSet rs = st.executeQuery("PRAGMA busy_timeout")) {
                    Assertions.assertTrue(rs.next());
                    Assertions.assertEquals(5000, rs.getInt(1));
                }
            }

            roundTrip(backend);
        }

        Assertions.assertTrue(db.exists());
    }

    @Test
    void mysqlDialectUpsertsAndDeletesInH2MysqlMode() throws Exception {
        HikariConfig cfg = new HikariConfig();
        cfg.setJdbcUrl("jdbc:h2:mem:sf_mysql_test_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        cfg.setMaximumPoolSize(2);
        HikariDataSource ds = new HikariDataSource(cfg);

        try (SqlBlockStorageBackend backend = new SqlBlockStorageBackend(ds, SqlDialect.MYSQL, "sf_")) {
            Assertions.assertEquals(SqlDialect.MYSQL, backend.getDialect());
            Assertions.assertTrue(backend.getSqliteFile().isEmpty());
            Assertions.assertEquals("1", backend.getMetadata("schema_version").orElseThrow());
            roundTrip(backend);
        }
    }

    @Test
    void applyBatchRollsBackAtomicallyOnFailure() throws Exception {
        File db = new File(tempDir, "rollback.db");

        try (SqlBlockStorageBackend backend = new SqlBlockStorageBackend(StorageConfig.sqlite(db))) {
            BlockKey a = new BlockKey("world", 1, 1, 1);
            // block_id is NOT NULL, so the second row violates the constraint after the first insert succeeded
            Assertions.assertThrows(SQLException.class, () -> backend.applyBatch(
                List.of(new BlockRow(a, "OK", "{}"), new BlockRow(new BlockKey("world", 2, 2, 2), null, "{}")),
                List.of(), List.of(), List.of(), Map.of(), List.of(), List.of()
            ));

            Assertions.assertTrue(backend.loadBlocks("world").isEmpty());

            // The connection must be usable again with autocommit restored
            backend.applyBatch(List.of(new BlockRow(a, "OK", "{}")), List.of(), List.of(), List.of(), Map.of(), List.of(), List.of());
            Assertions.assertEquals(1, backend.loadBlocks("world").size());
        }
    }

    @Test
    void sqliteVacuumIntoProducesReadableBackupFile() throws Exception {
        File db = new File(tempDir, "src.db");
        File backup = new File(tempDir, "backup.db");

        try (SqlBlockStorageBackend backend = new SqlBlockStorageBackend(StorageConfig.sqlite(db))) {
            BlockKey a = new BlockKey("world", 9, 9, 9);
            backend.applyBatch(List.of(new BlockRow(a, "BACKED_UP", "{}")), List.of(), List.of(), List.of(), Map.of(), List.of(), List.of());

            // stale destination must be replaced
            Assertions.assertTrue(backup.createNewFile());
            backend.createSqliteBackup(backup);
        }

        Assertions.assertTrue(backup.length() > 0);

        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + backup.getAbsolutePath()); Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT block_id FROM sf_blocks WHERE x = 9")) {
            Assertions.assertTrue(rs.next());
            Assertions.assertEquals("BACKED_UP", rs.getString(1));
        }
    }

    @Test
    void sqliteBackupRefusesToOverwriteTheLiveDatabase() throws Exception {
        File db = new File(tempDir, "live.db");

        try (SqlBlockStorageBackend backend = new SqlBlockStorageBackend(StorageConfig.sqlite(db))) {
            BlockKey a = new BlockKey("world", 4, 4, 4);
            backend.applyBatch(List.of(new BlockRow(a, "KEPT", "{}")), List.of(), List.of(), List.of(), Map.of(), List.of(), List.of());

            // The same file, also through another spelling of its path
            File samePath = new File(new File(tempDir, "sub" + File.separator + ".."), "live.db");
            SQLException direct = Assertions.assertThrows(SQLException.class, () -> backend.createSqliteBackup(db));
            SQLException indirect = Assertions.assertThrows(SQLException.class, () -> backend.createSqliteBackup(samePath));
            Assertions.assertTrue(direct.getMessage().contains("live database"), direct.getMessage());
            Assertions.assertTrue(indirect.getMessage().contains("live database"), indirect.getMessage());

            Assertions.assertEquals(List.of(new BlockRow(a, "KEPT", "{}")), backend.loadBlocks("world"));
        }
    }

    @Test
    void sqliteBackupCreatesMissingParentDirectories() throws Exception {
        File db = new File(tempDir, "src.db");
        File backup = new File(tempDir, "missing" + File.separator + "nested" + File.separator + "backup.db");

        try (SqlBlockStorageBackend backend = new SqlBlockStorageBackend(StorageConfig.sqlite(db))) {
            backend.applyBatch(List.of(new BlockRow(new BlockKey("world", 1, 1, 1), "NESTED", "{}")), List.of(), List.of(), List.of(), Map.of(), List.of(), List.of());
            backend.createSqliteBackup(backup);
        }

        Assertions.assertTrue(backup.length() > 0);
    }
}
