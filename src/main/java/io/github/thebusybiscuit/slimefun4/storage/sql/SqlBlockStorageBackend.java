package io.github.thebusybiscuit.slimefun4.storage.sql;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import javax.annotation.Nonnull;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageRecords.BlockKey;
import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageRecords.BlockRow;
import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageRecords.ChunkKey;
import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageRecords.ChunkRow;
import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageRecords.InventoryRow;

/**
 * Connection management, schema creation, reads and transactional batched writes for the
 * SQL block storage. Supports SQLite (WAL mode, single connection) and MySQL (HikariCP pool).
 *
 * @author Slimefun contributors
 */
public class SqlBlockStorageBackend implements AutoCloseable {

    private static final int BATCH_CHUNK_SIZE = 1000;
    private static final String SCHEMA_VERSION_KEY = "schema_version";
    private static final String SCHEMA_VERSION = "1";

    private final HikariDataSource dataSource;
    private final SqlDialect dialect;
    private final String prefix;
    private final File sqliteFile;
    private boolean closed;

    /**
     * Creates a backend from the given configuration, creating the schema if needed.
     *
     * @param config
     *            The storage configuration
     *
     * @throws SQLException
     *             If the connection or schema creation fails
     */
    public SqlBlockStorageBackend(@Nonnull StorageConfig config) throws SQLException {
        this.dialect = config.getDialect();
        this.prefix = SqlDialect.validateTablePrefix(config.getTablePrefix());

        HikariConfig hikari = new HikariConfig();

        if (dialect == SqlDialect.SQLITE) {
            File file = config.getSqliteFile().getAbsoluteFile();
            File parent = file.getParentFile();

            if (parent != null) {
                try {
                    Files.createDirectories(parent.toPath());
                } catch (IOException e) {
                    throw new SQLException("Could not create directory for SQLite database: " + parent, e);
                }
            }

            this.sqliteFile = file;
            hikari.setDriverClassName("org.sqlite.JDBC");
            hikari.setJdbcUrl("jdbc:sqlite:" + file.getPath());
            hikari.setMaximumPoolSize(1);
            hikari.setPoolName("Slimefun-SQLite");
            // sqlite-jdbc only reliably runs the first statement of a multi-statement init SQL,
            // so the PRAGMAs are passed as driver connection properties, applied on every connection.
            hikari.addDataSourceProperty("journal_mode", "WAL");
            hikari.addDataSourceProperty("synchronous", "NORMAL");
            hikari.addDataSourceProperty("busy_timeout", "5000");
        } else {
            this.sqliteFile = null;
            hikari.setDriverClassName("com.mysql.cj.jdbc.Driver");
            hikari.setJdbcUrl("jdbc:mysql://" + config.getHost() + ":" + config.getPort() + "/" + config.getDatabase()
                + "?useSSL=" + config.isUseSsl() + "&allowPublicKeyRetrieval=true&rewriteBatchedStatements=true&characterEncoding=utf8");
            hikari.setUsername(config.getUsername());
            hikari.setPassword(config.getPassword());
            hikari.setMaximumPoolSize(config.getPoolSize());
            hikari.setConnectionTimeout(config.getConnectionTimeoutMs());
            hikari.setPoolName("Slimefun-MySQL");
        }

        HikariDataSource ds = new HikariDataSource(hikari);
        this.dataSource = ds;

        try {
            initializeSchema();
        } catch (SQLException | RuntimeException e) {
            ds.close();
            throw e;
        }
    }

    /**
     * Creates a backend over an existing data source (used to test the MySQL dialect against H2).
     */
    SqlBlockStorageBackend(@Nonnull HikariDataSource ds, @Nonnull SqlDialect dialect, @Nonnull String tablePrefix) throws SQLException {
        this.dataSource = ds;
        this.dialect = dialect;
        this.prefix = SqlDialect.validateTablePrefix(tablePrefix);
        this.sqliteFile = null;

        try {
            initializeSchema();
        } catch (SQLException | RuntimeException e) {
            ds.close();
            throw e;
        }
    }

    private void initializeSchema() throws SQLException {
        try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
            for (String sql : dialect.createTableStatements(prefix)) {
                st.execute(sql);
            }
        }

        setMetadata(SCHEMA_VERSION_KEY, SCHEMA_VERSION);
    }

    Connection getConnection() throws SQLException {
        return dataSource.getConnection();
    }

    public @Nonnull SqlDialect getDialect() {
        return dialect;
    }

    public @Nonnull Optional<File> getSqliteFile() {
        return Optional.ofNullable(sqliteFile);
    }

    public @Nonnull List<BlockRow> loadBlocks(@Nonnull String worldName) throws SQLException {
        List<BlockRow> rows = new ArrayList<>();

        try (Connection conn = dataSource.getConnection(); PreparedStatement ps = conn.prepareStatement(dialect.selectBlocksByWorldSql(prefix))) {
            ps.setString(1, worldName);

            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    BlockKey key = new BlockKey(worldName, rs.getInt(1), rs.getInt(2), rs.getInt(3));
                    rows.add(new BlockRow(key, rs.getString(4), rs.getString(5)));
                }
            }
        }

        return rows;
    }

    public @Nonnull List<InventoryRow> loadInventories(@Nonnull String worldName) throws SQLException {
        List<InventoryRow> rows = new ArrayList<>();

        try (Connection conn = dataSource.getConnection(); PreparedStatement ps = conn.prepareStatement(dialect.selectInventoriesByWorldSql(prefix))) {
            ps.setString(1, worldName);

            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    BlockKey key = new BlockKey(worldName, rs.getInt(1), rs.getInt(2), rs.getInt(3));
                    rows.add(new InventoryRow(key, rs.getString(4), rs.getString(5)));
                }
            }
        }

        return rows;
    }

    public @Nonnull Map<String, String> loadUniversalInventories() throws SQLException {
        Map<String, String> result = new HashMap<>();

        try (Connection conn = dataSource.getConnection(); PreparedStatement ps = conn.prepareStatement(dialect.selectAllUniversalInventoriesSql(prefix)); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                result.put(rs.getString(1), rs.getString(2));
            }
        }

        return result;
    }

    public @Nonnull List<ChunkRow> loadChunks(@Nonnull String worldName) throws SQLException {
        List<ChunkRow> rows = new ArrayList<>();

        try (Connection conn = dataSource.getConnection(); PreparedStatement ps = conn.prepareStatement(dialect.selectChunksByWorldSql(prefix))) {
            ps.setString(1, worldName);

            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(new ChunkRow(new ChunkKey(worldName, rs.getInt(1), rs.getInt(2)), rs.getString(3)));
                }
            }
        }

        return rows;
    }

    public @Nonnull Optional<String> getMetadata(@Nonnull String key) throws SQLException {
        try (Connection conn = dataSource.getConnection(); PreparedStatement ps = conn.prepareStatement(dialect.selectMetadataSql(prefix))) {
            ps.setString(1, key);

            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.ofNullable(rs.getString(1)) : Optional.empty();
            }
        }
    }

    public void setMetadata(@Nonnull String key, @Nonnull String value) throws SQLException {
        try (Connection conn = dataSource.getConnection(); PreparedStatement ps = conn.prepareStatement(dialect.upsertMetadataSql(prefix))) {
            ps.setString(1, key);
            ps.setString(2, value);
            ps.executeUpdate();
        }
    }

    /**
     * Applies all given operations in a single transaction. If anything fails, the whole
     * transaction is rolled back and the exception is rethrown.
     */
    public void applyBatch(@Nonnull List<BlockRow> blockUpserts, @Nonnull List<BlockKey> blockDeletes, @Nonnull List<InventoryRow> invUpserts, @Nonnull List<BlockKey> invDeletes, @Nonnull Map<String, String> universalUpserts, @Nonnull List<ChunkRow> chunkUpserts, @Nonnull List<ChunkKey> chunkDeletes) throws SQLException {
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);

            try {
                // Deletes first, so an upsert for the same key within one batch can never be undone
                runBatch(conn, dialect.deleteBlockSql(prefix), blockDeletes, (ps, k) -> setBlockKey(ps, k));
                runBatch(conn, dialect.deleteInventorySql(prefix), invDeletes, (ps, k) -> setBlockKey(ps, k));
                runBatch(conn, dialect.deleteChunkSql(prefix), chunkDeletes, (ps, k) -> {
                    ps.setString(1, k.world());
                    ps.setInt(2, k.chunkX());
                    ps.setInt(3, k.chunkZ());
                });

                runBatch(conn, dialect.upsertBlockSql(prefix), blockUpserts, (ps, r) -> {
                    setBlockKey(ps, r.key());
                    ps.setString(5, r.blockId());
                    ps.setString(6, r.jsonData());
                });
                runBatch(conn, dialect.upsertInventorySql(prefix), invUpserts, (ps, r) -> {
                    setBlockKey(ps, r.key());
                    ps.setString(5, r.presetId());
                    ps.setString(6, r.yamlContents());
                });
                runBatch(conn, dialect.upsertUniversalInventorySql(prefix), new ArrayList<>(universalUpserts.entrySet()), (ps, e) -> {
                    ps.setString(1, e.getKey());
                    ps.setString(2, e.getValue());
                });
                runBatch(conn, dialect.upsertChunkSql(prefix), chunkUpserts, (ps, r) -> {
                    ps.setString(1, r.key().world());
                    ps.setInt(2, r.key().chunkX());
                    ps.setInt(3, r.key().chunkZ());
                    ps.setString(4, r.jsonData());
                });

                conn.commit();
            } catch (SQLException | RuntimeException e) {
                try {
                    conn.rollback();
                } catch (SQLException rollbackError) {
                    e.addSuppressed(rollbackError);
                }

                throw e;
            } finally {
                try {
                    conn.setAutoCommit(true);
                } catch (SQLException ignored) {
                    // The connection is closed (returned to the pool) right after this anyway
                }
            }
        }
    }

    private static void setBlockKey(PreparedStatement ps, BlockKey key) throws SQLException {
        ps.setString(1, key.world());
        ps.setInt(2, key.x());
        ps.setInt(3, key.y());
        ps.setInt(4, key.z());
    }

    private <T> void runBatch(Connection conn, String sql, List<T> items, ParameterBinder<T> binder) throws SQLException {
        if (items.isEmpty()) {
            return;
        }

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            int pending = 0;

            for (T item : items) {
                binder.bind(ps, item);
                ps.addBatch();
                pending++;

                if (pending >= BATCH_CHUNK_SIZE) {
                    ps.executeBatch();
                    pending = 0;
                }
            }

            if (pending > 0) {
                ps.executeBatch();
            }
        }
    }

    /**
     * Writes a consistent copy of the SQLite database to the given file using {@code VACUUM INTO}.
     * An existing file at the destination is deleted first, missing parent directories are created.
     *
     * @throws SQLException
     *             If this is not a SQLite backend, the destination is the live database (or one of its
     *             {@code -wal} / {@code -shm} files) or the backup fails
     */
    public void createSqliteBackup(@Nonnull File destinationFile) throws SQLException {
        if (dialect != SqlDialect.SQLITE) {
            throw new SQLException("Backups via VACUUM INTO are only supported for SQLite");
        }

        File destination;

        try {
            destination = destinationFile.getCanonicalFile();

            // The old file at the destination is deleted below: never let that be the database itself
            if (sqliteFile != null) {
                String live = sqliteFile.getCanonicalPath();

                for (String path : new String[] { live, live + "-wal", live + "-shm", live + "-journal" }) {
                    if (destination.getPath().equalsIgnoreCase(path)) {
                        throw new SQLException("The backup destination is the live database (or one of its files): " + destination);
                    }
                }
            }

            File parent = destination.getParentFile();

            if (parent != null) {
                Files.createDirectories(parent.toPath());
            }
        } catch (IOException e) {
            throw new SQLException("Could not prepare the backup destination: " + destinationFile, e);
        }

        try {
            Files.deleteIfExists(destination.toPath());
        } catch (IOException e) {
            throw new SQLException("Could not delete stale backup file: " + destination, e);
        }

        try (Connection conn = dataSource.getConnection(); PreparedStatement ps = conn.prepareStatement("VACUUM INTO ?")) {
            ps.setString(1, destination.getPath());
            ps.execute();
        }
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }

        closed = true;

        if (dialect == SqlDialect.SQLITE && !dataSource.isClosed()) {
            try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
                st.execute("PRAGMA wal_checkpoint(TRUNCATE)");
            } catch (SQLException e) {
                // Not fatal: the WAL is simply replayed on the next start
            }
        }

        dataSource.close();
    }

    @FunctionalInterface
    private interface ParameterBinder<T> {

        void bind(PreparedStatement ps, T item) throws SQLException;

    }

}
