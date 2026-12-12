package io.github.thebusybiscuit.slimefun4.storage.sql;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.bakedlibs.dough.config.Config;

import be.seeseemelk.mockbukkit.MockBukkit;

class TestSqlDialectAndConfig {

    @BeforeAll
    static void load() {
        MockBukkit.mock();
    }

    @AfterAll
    static void unload() {
        MockBukkit.unmock();
    }

    @TempDir
    File tempDir;

    private Config configWith(String yaml) throws IOException {
        File file = new File(tempDir, "config.yml");
        Files.writeString(file.toPath(), yaml);
        return new Config(file);
    }

    @Test
    void defaultsToSqliteWhenStorageSectionMissing() throws IOException {
        StorageConfig cfg = StorageConfig.fromConfig(configWith(""));
        Assertions.assertEquals(SqlDialect.SQLITE, cfg.getDialect());
        Assertions.assertEquals("data-storage/Slimefun/blocks.db", cfg.getSqliteFile().getPath().replace('\\', '/'));
        Assertions.assertEquals(15, cfg.getFlushIntervalSeconds());
        Assertions.assertEquals(1000L, cfg.getStructuralFlushDelayMs());
        Assertions.assertEquals("sf_", cfg.getTablePrefix());
    }

    @Test
    void parsesMysqlSettings() throws IOException {
        StorageConfig cfg = StorageConfig.fromConfig(configWith(String.join("\n",
            "storage:",
            "  type: MySQL",
            "  flush-interval-seconds: 30",
            "  structural-flush-delay-ms: 250",
            "  mysql:",
            "    host: db.example",
            "    port: 3307",
            "    database: sf",
            "    username: bob",
            "    password: secret",
            "    table-prefix: custom_",
            "    use-ssl: true",
            "    pool-size: 4",
            "    connection-timeout-ms: 5000",
            "")));
        Assertions.assertEquals(SqlDialect.MYSQL, cfg.getDialect());
        Assertions.assertEquals(30, cfg.getFlushIntervalSeconds());
        Assertions.assertEquals(250L, cfg.getStructuralFlushDelayMs());
        Assertions.assertEquals("db.example", cfg.getHost());
        Assertions.assertEquals(3307, cfg.getPort());
        Assertions.assertEquals("sf", cfg.getDatabase());
        Assertions.assertEquals("bob", cfg.getUsername());
        Assertions.assertEquals("secret", cfg.getPassword());
        Assertions.assertEquals("custom_", cfg.getTablePrefix());
        Assertions.assertTrue(cfg.isUseSsl());
        Assertions.assertEquals(4, cfg.getPoolSize());
        Assertions.assertEquals(5000L, cfg.getConnectionTimeoutMs());
    }

    @Test
    void rejectsInvalidTablePrefixInConfig() throws IOException {
        Config cfg = configWith("storage:\n  mysql:\n    table-prefix: 'x; DROP TABLE y;--'\n");
        Assertions.assertThrows(IllegalArgumentException.class, () -> StorageConfig.fromConfig(cfg));
    }

    @Test
    void sqliteFactoryUsesSqliteDefaults() {
        File db = new File(tempDir, "x.db");
        StorageConfig cfg = StorageConfig.sqlite(db);
        Assertions.assertEquals(SqlDialect.SQLITE, cfg.getDialect());
        Assertions.assertEquals(db, cfg.getSqliteFile());
        Assertions.assertEquals("sf_", cfg.getTablePrefix());
    }

    @Test
    void validatesTablePrefix() {
        Assertions.assertThrows(IllegalArgumentException.class, () -> SqlDialect.validateTablePrefix("sf_; DROP TABLE x;--"));
        Assertions.assertThrows(IllegalArgumentException.class, () -> SqlDialect.validateTablePrefix("a".repeat(33)));
        Assertions.assertThrows(IllegalArgumentException.class, () -> SqlDialect.validateTablePrefix(null));
        Assertions.assertEquals("custom_sf_", SqlDialect.validateTablePrefix("custom_sf_"));
        Assertions.assertEquals("", SqlDialect.validateTablePrefix(""));
    }

    @Test
    void generatesDialectSpecificUpsertSql() {
        Assertions.assertTrue(SqlDialect.SQLITE.upsertBlockSql("sf_").contains("ON CONFLICT"));
        Assertions.assertTrue(SqlDialect.MYSQL.upsertBlockSql("sf_").contains("ON DUPLICATE KEY UPDATE"));
        Assertions.assertTrue(SqlDialect.MYSQL.upsertMetadataSql("sf_").contains("sf_metadata"));
    }

    @Test
    void createTableStatementsDifferPerDialect() {
        String sqlite = String.join("\n", SqlDialect.SQLITE.createTableStatements("sf_"));
        String mysql = String.join("\n", SqlDialect.MYSQL.createTableStatements("sf_"));
        Assertions.assertTrue(sqlite.contains("CREATE INDEX IF NOT EXISTS idx_sf_blocks_world ON sf_blocks (world)"));
        Assertions.assertFalse(mysql.contains("CREATE INDEX"));
        Assertions.assertTrue(mysql.contains("INDEX idx_sf_blocks_world (world)"));
        Assertions.assertTrue(mysql.contains("MEDIUMTEXT"));
        // Block and chunk JSON can exceed MySQL's 64 KB TEXT limit
        Assertions.assertFalse(mysql.contains("data TEXT"));
        Assertions.assertTrue(mysql.contains("block_id VARCHAR(128) NOT NULL, data MEDIUMTEXT NOT NULL"));
        Assertions.assertTrue(mysql.contains("chunk_z INT NOT NULL, data MEDIUMTEXT NOT NULL"));
        Assertions.assertTrue(sqlite.contains("data TEXT NOT NULL"));
        Assertions.assertTrue(sqlite.contains("sf_metadata"));
    }

    @Test
    void rejectsInvalidPrefixInStatements() {
        Assertions.assertThrows(IllegalArgumentException.class, () -> SqlDialect.SQLITE.upsertBlockSql("bad prefix"));
        Assertions.assertThrows(IllegalArgumentException.class, () -> SqlDialect.MYSQL.createTableStatements("a-b"));
    }

    @Test
    void rejectsUnknownStorageType() throws IOException {
        Config cfg = configWith("storage:\n  type: postgres\n");
        IllegalArgumentException e = Assertions.assertThrows(IllegalArgumentException.class, () -> StorageConfig.fromConfig(cfg));
        Assertions.assertTrue(e.getMessage().contains("sqlite") && e.getMessage().contains("mysql"));
    }

    @Test
    void clampsNumericSettings() throws IOException {
        StorageConfig cfg = StorageConfig.fromConfig(configWith(String.join("\n",
            "storage:",
            "  flush-interval-seconds: 0",
            "  structural-flush-delay-ms: -5",
            "  mysql:",
            "    port: 70000",
            "    pool-size: 0",
            "")));
        Assertions.assertEquals(1, cfg.getFlushIntervalSeconds());
        Assertions.assertEquals(0L, cfg.getStructuralFlushDelayMs());
        Assertions.assertEquals(3306, cfg.getPort());
        Assertions.assertEquals(1, cfg.getPoolSize());
    }
}
