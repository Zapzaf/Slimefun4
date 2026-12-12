package io.github.thebusybiscuit.slimefun4.storage.sql;

/**
 * Lightweight value types shared by the SQL block storage classes.
 *
 * @author Slimefun contributors
 */
public final class BlockStorageRecords {

    private BlockStorageRecords() {}

    /** Identifies a block position by world name and coordinates. */
    public record BlockKey(String world, int x, int y, int z) {}

    /** Identifies a chunk by world name and chunk coordinates. */
    public record ChunkKey(String world, int chunkX, int chunkZ) {}

    /** A persisted Slimefun block with its JSON data. */
    public record BlockRow(BlockKey key, String blockId, String jsonData) {}

    /** A persisted block inventory with its YAML contents. */
    public record InventoryRow(BlockKey key, String presetId, String yamlContents) {}

    /** A persisted chunk with its JSON data. */
    public record ChunkRow(ChunkKey key, String jsonData) {}

}
