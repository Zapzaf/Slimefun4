package io.github.thebusybiscuit.slimefun4.storage.sql;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

import javax.annotation.Nonnull;

/**
 * The supported SQL dialects for block storage. Each dialect knows how to create the
 * schema and how to build every parameterized statement we use, for a given (validated)
 * table prefix.
 *
 * @author Slimefun contributors
 */
public enum SqlDialect {

    SQLITE {
        @Override
        public List<String> createTableStatements(@Nonnull String prefix) {
            String p = validateTablePrefix(prefix);
            List<String> statements = new ArrayList<>();

            statements.add("CREATE TABLE IF NOT EXISTS " + p + "blocks ("
                + "world VARCHAR(128) NOT NULL, x INT NOT NULL, y INT NOT NULL, z INT NOT NULL, "
                + "block_id VARCHAR(128) NOT NULL, data TEXT NOT NULL, "
                + "PRIMARY KEY (world, x, y, z))");
            statements.add("CREATE INDEX IF NOT EXISTS idx_" + p + "blocks_world ON " + p + "blocks (world)");

            statements.add("CREATE TABLE IF NOT EXISTS " + p + "block_inventories ("
                + "world VARCHAR(128) NOT NULL, x INT NOT NULL, y INT NOT NULL, z INT NOT NULL, "
                + "preset_id VARCHAR(128) NOT NULL, contents MEDIUMTEXT NOT NULL, "
                + "PRIMARY KEY (world, x, y, z))");
            statements.add("CREATE INDEX IF NOT EXISTS idx_" + p + "block_inventories_world ON " + p + "block_inventories (world)");

            statements.add("CREATE TABLE IF NOT EXISTS " + p + "universal_inventories ("
                + "preset_id VARCHAR(128) NOT NULL PRIMARY KEY, contents MEDIUMTEXT NOT NULL)");

            statements.add("CREATE TABLE IF NOT EXISTS " + p + "chunks ("
                + "world VARCHAR(128) NOT NULL, chunk_x INT NOT NULL, chunk_z INT NOT NULL, "
                + "data TEXT NOT NULL, PRIMARY KEY (world, chunk_x, chunk_z))");
            statements.add("CREATE INDEX IF NOT EXISTS idx_" + p + "chunks_world ON " + p + "chunks (world)");

            statements.add("CREATE TABLE IF NOT EXISTS " + p + "metadata ("
                + "meta_key VARCHAR(64) NOT NULL PRIMARY KEY, meta_value VARCHAR(255) NOT NULL)");

            return Collections.unmodifiableList(statements);
        }

        @Override
        String upsert(String table, String columns, String placeholders, String keyColumns, String... updateColumns) {
            StringBuilder updates = new StringBuilder();
            for (String column : updateColumns) {
                if (updates.length() > 0) {
                    updates.append(", ");
                }
                updates.append(column).append(" = excluded.").append(column);
            }
            return "INSERT INTO " + table + " (" + columns + ") VALUES (" + placeholders + ") ON CONFLICT(" + keyColumns + ") DO UPDATE SET " + updates;
        }
    },

    MYSQL {
        @Override
        public List<String> createTableStatements(@Nonnull String prefix) {
            String p = validateTablePrefix(prefix);
            List<String> statements = new ArrayList<>();

            // MySQL has no CREATE INDEX IF NOT EXISTS, so secondary indexes are declared inline
            statements.add("CREATE TABLE IF NOT EXISTS " + p + "blocks ("
                + "world VARCHAR(128) NOT NULL, x INT NOT NULL, y INT NOT NULL, z INT NOT NULL, "
                + "block_id VARCHAR(128) NOT NULL, data MEDIUMTEXT NOT NULL, "
                + "PRIMARY KEY (world, x, y, z), INDEX idx_" + p + "blocks_world (world))");

            statements.add("CREATE TABLE IF NOT EXISTS " + p + "block_inventories ("
                + "world VARCHAR(128) NOT NULL, x INT NOT NULL, y INT NOT NULL, z INT NOT NULL, "
                + "preset_id VARCHAR(128) NOT NULL, contents MEDIUMTEXT NOT NULL, "
                + "PRIMARY KEY (world, x, y, z), INDEX idx_" + p + "block_inventories_world (world))");

            statements.add("CREATE TABLE IF NOT EXISTS " + p + "universal_inventories ("
                + "preset_id VARCHAR(128) NOT NULL PRIMARY KEY, contents MEDIUMTEXT NOT NULL)");

            statements.add("CREATE TABLE IF NOT EXISTS " + p + "chunks ("
                + "world VARCHAR(128) NOT NULL, chunk_x INT NOT NULL, chunk_z INT NOT NULL, "
                + "data MEDIUMTEXT NOT NULL, PRIMARY KEY (world, chunk_x, chunk_z), INDEX idx_" + p + "chunks_world (world))");

            statements.add("CREATE TABLE IF NOT EXISTS " + p + "metadata ("
                + "meta_key VARCHAR(64) NOT NULL PRIMARY KEY, meta_value VARCHAR(255) NOT NULL)");

            return Collections.unmodifiableList(statements);
        }

        @Override
        String upsert(String table, String columns, String placeholders, String keyColumns, String... updateColumns) {
            StringBuilder updates = new StringBuilder();
            for (String column : updateColumns) {
                if (updates.length() > 0) {
                    updates.append(", ");
                }
                updates.append(column).append(" = VALUES(").append(column).append(')');
            }
            return "INSERT INTO " + table + " (" + columns + ") VALUES (" + placeholders + ") ON DUPLICATE KEY UPDATE " + updates;
        }
    };

    private static final Pattern TABLE_PREFIX = Pattern.compile("^[a-zA-Z0-9_]{0,32}$");

    /**
     * Validates a table prefix against {@code ^[a-zA-Z0-9_]{0,32}$}.
     *
     * @param prefix
     *            The prefix to validate
     *
     * @return The same prefix, if valid
     *
     * @throws IllegalArgumentException
     *             If the prefix is null or contains illegal characters
     */
    public static @Nonnull String validateTablePrefix(String prefix) {
        if (prefix == null || !TABLE_PREFIX.matcher(prefix).matches()) {
            throw new IllegalArgumentException("Invalid table prefix, it must match ^[a-zA-Z0-9_]{0,32}$: " + prefix);
        }

        return prefix;
    }

    /**
     * Builds an upsert statement in this dialect's syntax.
     */
    abstract String upsert(String table, String columns, String placeholders, String keyColumns, String... updateColumns);

    public abstract @Nonnull List<String> createTableStatements(@Nonnull String prefix);

    public @Nonnull String upsertBlockSql(@Nonnull String prefix) {
        return upsert(validateTablePrefix(prefix) + "blocks", "world, x, y, z, block_id, data", "?, ?, ?, ?, ?, ?", "world, x, y, z", "block_id", "data");
    }

    public @Nonnull String deleteBlockSql(@Nonnull String prefix) {
        return "DELETE FROM " + validateTablePrefix(prefix) + "blocks WHERE world = ? AND x = ? AND y = ? AND z = ?";
    }

    public @Nonnull String selectBlocksByWorldSql(@Nonnull String prefix) {
        return "SELECT x, y, z, block_id, data FROM " + validateTablePrefix(prefix) + "blocks WHERE world = ?";
    }

    public @Nonnull String upsertInventorySql(@Nonnull String prefix) {
        return upsert(validateTablePrefix(prefix) + "block_inventories", "world, x, y, z, preset_id, contents", "?, ?, ?, ?, ?, ?", "world, x, y, z", "preset_id", "contents");
    }

    public @Nonnull String deleteInventorySql(@Nonnull String prefix) {
        return "DELETE FROM " + validateTablePrefix(prefix) + "block_inventories WHERE world = ? AND x = ? AND y = ? AND z = ?";
    }

    public @Nonnull String selectInventoriesByWorldSql(@Nonnull String prefix) {
        return "SELECT x, y, z, preset_id, contents FROM " + validateTablePrefix(prefix) + "block_inventories WHERE world = ?";
    }

    public @Nonnull String upsertUniversalInventorySql(@Nonnull String prefix) {
        return upsert(validateTablePrefix(prefix) + "universal_inventories", "preset_id, contents", "?, ?", "preset_id", "contents");
    }

    public @Nonnull String selectAllUniversalInventoriesSql(@Nonnull String prefix) {
        return "SELECT preset_id, contents FROM " + validateTablePrefix(prefix) + "universal_inventories";
    }

    public @Nonnull String upsertChunkSql(@Nonnull String prefix) {
        return upsert(validateTablePrefix(prefix) + "chunks", "world, chunk_x, chunk_z, data", "?, ?, ?, ?", "world, chunk_x, chunk_z", "data");
    }

    public @Nonnull String deleteChunkSql(@Nonnull String prefix) {
        return "DELETE FROM " + validateTablePrefix(prefix) + "chunks WHERE world = ? AND chunk_x = ? AND chunk_z = ?";
    }

    public @Nonnull String selectChunksByWorldSql(@Nonnull String prefix) {
        return "SELECT chunk_x, chunk_z, data FROM " + validateTablePrefix(prefix) + "chunks WHERE world = ?";
    }

    public @Nonnull String upsertMetadataSql(@Nonnull String prefix) {
        return upsert(validateTablePrefix(prefix) + "metadata", "meta_key, meta_value", "?, ?", "meta_key", "meta_value");
    }

    public @Nonnull String selectMetadataSql(@Nonnull String prefix) {
        return "SELECT meta_value FROM " + validateTablePrefix(prefix) + "metadata WHERE meta_key = ?";
    }

}
