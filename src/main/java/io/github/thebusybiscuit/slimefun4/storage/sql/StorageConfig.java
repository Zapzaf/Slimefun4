package io.github.thebusybiscuit.slimefun4.storage.sql;

import java.io.File;
import java.util.Locale;

import javax.annotation.Nonnull;

import io.github.bakedlibs.dough.config.Config;

/**
 * Immutable settings for the SQL block storage, parsed from the {@code storage} section of the config.yml.
 * Missing values fall back to defaults (SQLite).
 *
 * @author Slimefun contributors
 */
public final class StorageConfig {

    private static final String DEFAULT_SQLITE_FILE = "data-storage/Slimefun/blocks.db";
    private static final int DEFAULT_FLUSH_INTERVAL_SECONDS = 15;
    private static final long DEFAULT_STRUCTURAL_FLUSH_DELAY_MS = 1000L;
    private static final String DEFAULT_TABLE_PREFIX = "sf_";

    private final SqlDialect dialect;
    private final int flushIntervalSeconds;
    private final long structuralFlushDelayMs;
    private final File sqliteFile;
    private final String host;
    private final int port;
    private final String database;
    private final String username;
    private final String password;
    private final String tablePrefix;
    private final boolean useSsl;
    private final int poolSize;
    private final long connectionTimeoutMs;

    private StorageConfig(SqlDialect dialect, int flushIntervalSeconds, long structuralFlushDelayMs, File sqliteFile, String host, int port, String database, String username, String password, String tablePrefix, boolean useSsl, int poolSize, long connectionTimeoutMs) {
        this.dialect = dialect;
        this.flushIntervalSeconds = flushIntervalSeconds;
        this.structuralFlushDelayMs = structuralFlushDelayMs;
        this.sqliteFile = sqliteFile;
        this.host = host;
        this.port = port;
        this.database = database;
        this.username = username;
        this.password = password;
        this.tablePrefix = SqlDialect.validateTablePrefix(tablePrefix);
        this.useSsl = useSsl;
        this.poolSize = poolSize;
        this.connectionTimeoutMs = connectionTimeoutMs;
    }

    /**
     * Creates a SQLite configuration for the given file, with default values for everything else.
     */
    public static @Nonnull StorageConfig sqlite(@Nonnull File dbFile) {
        return new StorageConfig(SqlDialect.SQLITE, DEFAULT_FLUSH_INTERVAL_SECONDS, DEFAULT_STRUCTURAL_FLUSH_DELAY_MS, dbFile, "localhost", 3306, "slimefun", "root", "", DEFAULT_TABLE_PREFIX, false, 8, 10000L);
    }

    /**
     * Parses the {@code storage} section of the given config.
     *
     * @throws IllegalArgumentException
     *             If the table prefix is invalid
     */
    public static @Nonnull StorageConfig fromConfig(@Nonnull Config cfg) {
        SqlDialect dialect = parseDialect(cfg);

        return new StorageConfig(
            dialect,
            Math.max(1, getInt(cfg, "storage.flush-interval-seconds", DEFAULT_FLUSH_INTERVAL_SECONDS)),
            Math.max(0L, getLong(cfg, "storage.structural-flush-delay-ms", DEFAULT_STRUCTURAL_FLUSH_DELAY_MS)),
            new File(getString(cfg, "storage.sqlite.file", DEFAULT_SQLITE_FILE)),
            getString(cfg, "storage.mysql.host", "localhost"),
            parsePort(getInt(cfg, "storage.mysql.port", 3306)),
            getString(cfg, "storage.mysql.database", "slimefun"),
            getString(cfg, "storage.mysql.username", "root"),
            getString(cfg, "storage.mysql.password", ""),
            getString(cfg, "storage.mysql.table-prefix", DEFAULT_TABLE_PREFIX),
            cfg.contains("storage.mysql.use-ssl") ? cfg.getBoolean("storage.mysql.use-ssl") : false,
            Math.max(1, getInt(cfg, "storage.mysql.pool-size", 8)),
            getLong(cfg, "storage.mysql.connection-timeout-ms", 10000L)
        );
    }

    private static SqlDialect parseDialect(Config cfg) {
        if (!cfg.contains("storage.type")) {
            return SqlDialect.SQLITE;
        }

        String type = cfg.getString("storage.type");
        String normalized = type == null ? "" : type.trim().toLowerCase(Locale.ROOT);

        if (normalized.equals("sqlite")) {
            return SqlDialect.SQLITE;
        } else if (normalized.equals("mysql")) {
            return SqlDialect.MYSQL;
        }

        throw new IllegalArgumentException("Unknown storage.type '" + type + "', valid values are: sqlite, mysql");
    }

    private static int parsePort(int port) {
        return port >= 1 && port <= 65535 ? port : 3306;
    }

    private static String getString(Config cfg, String path, String def) {
        if (!cfg.contains(path)) {
            return def;
        }

        String value = cfg.getString(path);
        return value == null ? def : value;
    }

    private static int getInt(Config cfg, String path, int def) {
        return cfg.contains(path) ? cfg.getInt(path) : def;
    }

    private static long getLong(Config cfg, String path, long def) {
        return cfg.contains(path) ? cfg.getLong(path) : def;
    }

    public @Nonnull SqlDialect getDialect() {
        return dialect;
    }

    public int getFlushIntervalSeconds() {
        return flushIntervalSeconds;
    }

    public long getStructuralFlushDelayMs() {
        return structuralFlushDelayMs;
    }

    public @Nonnull File getSqliteFile() {
        return sqliteFile;
    }

    public @Nonnull String getHost() {
        return host;
    }

    public int getPort() {
        return port;
    }

    public @Nonnull String getDatabase() {
        return database;
    }

    public @Nonnull String getUsername() {
        return username;
    }

    public @Nonnull String getPassword() {
        return password;
    }

    public @Nonnull String getTablePrefix() {
        return tablePrefix;
    }

    public boolean isUseSsl() {
        return useSsl;
    }

    public int getPoolSize() {
        return poolSize;
    }

    public long getConnectionTimeoutMs() {
        return connectionTimeoutMs;
    }

}
