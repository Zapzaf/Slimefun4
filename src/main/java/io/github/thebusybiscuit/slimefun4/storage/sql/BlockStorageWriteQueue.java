package io.github.thebusybiscuit.slimefun4.storage.sql;

import java.sql.SQLException;
import java.util.AbstractMap.SimpleImmutableEntry;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageRecords.BlockKey;
import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageRecords.BlockRow;
import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageRecords.ChunkKey;
import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageRecords.ChunkRow;
import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageRecords.InventoryRow;

/**
 * A write-behind queue in front of {@link SqlBlockStorageBackend}, drained by a single daemon
 * writer thread ({@code "Slimefun-Storage-Writer"}).
 * <p>
 * Every table has one pending entry per key holding the latest operation (an upsert or a delete),
 * so a key never appears in both the delete and the upsert list of one batch. Each entry carries a
 * unique, monotonically increasing sequence number.
 * <p>
 * A flush snapshots all pending entries under {@code flushLock}, writes them in one transaction, and
 * only after a successful commit removes each entry via {@code map.remove(key, capturedEntry)}. An
 * entry replaced by a newer write while the transaction ran is therefore kept for the next flush. If
 * the transaction fails nothing is removed, so every write is retried by the next flush.
 * <p>
 * Structural operations schedule a debounced flush after {@code structuralFlushDelayMs}; volatile
 * block updates wait for the periodic flush (every {@code periodicFlushIntervalMs}) or the next
 * structural flush. {@link #flushNow()} may be called from any thread.
 * <p>
 * After {@link #shutdown()} the queue still accepts operations (nothing is scheduled any more), so a
 * caller can record late writes and persist them with a final {@link #flushNow()}.
 *
 * @author Slimefun contributors
 */
public class BlockStorageWriteQueue {

    static final String THREAD_NAME = "Slimefun-Storage-Writer";
    private static final long SHUTDOWN_TIMEOUT_SECONDS = 30;
    private static final long FINAL_FLUSH_LOCK_TIMEOUT_MS = 10_000;

    private final SqlBlockStorageBackend backend;
    private final long structuralFlushDelayMs;
    private final long periodicFlushIntervalMs;
    private final Logger logger;

    private final AtomicLong seqGen = new AtomicLong();
    private final ReentrantLock flushLock = new ReentrantLock();
    private final AtomicBoolean structuralFlushScheduled = new AtomicBoolean(false);

    /** A {@code null} value means the row is to be deleted. */
    private final Map<BlockKey, PendingOp<BlockRow>> blocks = new ConcurrentHashMap<>();
    private final Map<BlockKey, PendingOp<InventoryRow>> inventories = new ConcurrentHashMap<>();
    private final Map<String, PendingOp<String>> universalInventories = new ConcurrentHashMap<>();
    private final Map<ChunkKey, PendingOp<ChunkRow>> chunks = new ConcurrentHashMap<>();

    private final Object lifecycleLock = new Object();
    private volatile ScheduledThreadPoolExecutor executor;
    private volatile boolean shutdown;
    private volatile long finalFlushLockTimeoutMs = FINAL_FLUSH_LOCK_TIMEOUT_MS;

    /** Only accessed while holding {@code flushLock}. */
    private int consecutiveFailures;

    /**
     * Creates a new write queue. Call {@link #start()} to start the writer thread.
     *
     * @param backend
     *            The backend to write to
     * @param structuralFlushDelayMs
     *            The debounce delay before structural changes are flushed, {@code >= 0}
     * @param periodicFlushIntervalMs
     *            The interval of the periodic flush, {@code > 0}
     * @param logger
     *            The logger for flush failures
     */
    public BlockStorageWriteQueue(@Nonnull SqlBlockStorageBackend backend, long structuralFlushDelayMs, long periodicFlushIntervalMs, @Nonnull Logger logger) {
        if (structuralFlushDelayMs < 0) {
            throw new IllegalArgumentException("structuralFlushDelayMs must not be negative: " + structuralFlushDelayMs);
        }

        if (periodicFlushIntervalMs <= 0) {
            throw new IllegalArgumentException("periodicFlushIntervalMs must be positive: " + periodicFlushIntervalMs);
        }

        this.backend = backend;
        this.structuralFlushDelayMs = structuralFlushDelayMs;
        this.periodicFlushIntervalMs = periodicFlushIntervalMs;
        this.logger = logger;
    }

    /**
     * Starts the single daemon writer thread with the periodic flush. Does nothing if already started
     * or shut down.
     */
    public void start() {
        synchronized (lifecycleLock) {
            if (executor != null || shutdown) {
                return;
            }

            ScheduledThreadPoolExecutor ex = new ScheduledThreadPoolExecutor(1, runnable -> {
                Thread thread = new Thread(runnable, THREAD_NAME);
                thread.setDaemon(true);
                return thread;
            });

            // On shutdown, drop waiting runs: the final synchronous flush covers them
            ex.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
            ex.setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
            ex.setRemoveOnCancelPolicy(true);
            ex.scheduleWithFixedDelay(this::runFlushSafely, periodicFlushIntervalMs, periodicFlushIntervalMs, TimeUnit.MILLISECONDS);
            executor = ex;
        }

        // Operations queued before start() should not wait for the periodic flush
        if (getPendingCount() > 0) {
            scheduleStructuralFlush();
        }
    }

    /**
     * Queues an upsert of a block. Structural changes (placing, moving, changing the id) are flushed
     * after the debounce delay; volatile changes (e.g. {@code energy-charge}) wait for the periodic
     * flush. A volatile upsert that replaces a pending structural operation keeps its urgency.
     * <p>
     * All queue methods reject {@code null} arguments (including a {@code null} world name in a key)
     * with a {@link NullPointerException} before anything is queued: every column is {@code NOT NULL},
     * so a single such entry would otherwise fail every later batch.
     */
    public void queueBlockUpsert(@Nonnull BlockKey key, @Nonnull String blockId, @Nonnull String jsonData, boolean structural) {
        BlockRow row = new BlockRow(requireValid(key), Objects.requireNonNull(blockId, "blockId"), Objects.requireNonNull(jsonData, "jsonData"));
        PendingOp<BlockRow> op = blocks.compute(key, (k, previous) -> new PendingOp<>(seqGen.incrementAndGet(), row, structural || (previous != null && previous.structural)));

        if (op.structural) {
            scheduleStructuralFlush();
        }
    }

    /** Queues the deletion of a block, replacing any pending upsert for it. Always structural. */
    public void queueBlockDelete(@Nonnull BlockKey key) {
        queueStructural(blocks, requireValid(key), null);
    }

    /** Queues an upsert of a block inventory. Always structural. */
    public void queueInventoryUpsert(@Nonnull BlockKey key, @Nonnull String presetId, @Nonnull String yamlContents) {
        InventoryRow row = new InventoryRow(requireValid(key), Objects.requireNonNull(presetId, "presetId"), Objects.requireNonNull(yamlContents, "yamlContents"));
        queueStructural(inventories, key, row);
    }

    /** Queues the deletion of a block inventory, replacing any pending upsert for it. Always structural. */
    public void queueInventoryDelete(@Nonnull BlockKey key) {
        queueStructural(inventories, requireValid(key), null);
    }

    /** Queues an upsert of a universal inventory. Always structural. */
    public void queueUniversalInventoryUpsert(@Nonnull String presetId, @Nonnull String yamlContents) {
        Objects.requireNonNull(presetId, "presetId");
        queueStructural(universalInventories, presetId, Objects.requireNonNull(yamlContents, "yamlContents"));
    }

    /** Queues an upsert of chunk data. Always structural. */
    public void queueChunkUpsert(@Nonnull ChunkKey key, @Nonnull String jsonData) {
        ChunkRow row = new ChunkRow(requireValid(key), Objects.requireNonNull(jsonData, "jsonData"));
        queueStructural(chunks, key, row);
    }

    /** Queues the deletion of chunk data, replacing any pending upsert for it. Always structural. */
    public void queueChunkDelete(@Nonnull ChunkKey key) {
        queueStructural(chunks, requireValid(key), null);
    }

    private static BlockKey requireValid(BlockKey key) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(key.world(), "key.world");
        return key;
    }

    private static ChunkKey requireValid(ChunkKey key) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(key.world(), "key.world");
        return key;
    }

    private <K, V> void queueStructural(Map<K, PendingOp<V>> map, K key, @Nullable V value) {
        // compute() makes sequence numbers increase in the order the entries replace each other
        map.compute(key, (k, previous) -> new PendingOp<>(seqGen.incrementAndGet(), value, true));
        scheduleStructuralFlush();
    }

    /**
     * @return The number of pending operations (one per key and table). This is approximate while
     *         other threads are queueing or flushing.
     */
    public int getPendingCount() {
        return blocks.size() + inventories.size() + universalInventories.size() + chunks.size();
    }

    private void scheduleStructuralFlush() {
        // The entry is already in its map: a run that clears the flag afterwards will snapshot it
        if (!structuralFlushScheduled.compareAndSet(false, true)) {
            return;
        }

        ScheduledThreadPoolExecutor ex = executor;

        if (ex == null || shutdown) {
            // Not started or shut down: the caller's flushNow() persists the entry
            structuralFlushScheduled.set(false);
            return;
        }

        try {
            ex.schedule(this::runStructuralFlush, structuralFlushDelayMs, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) {
            structuralFlushScheduled.set(false);
        }
    }

    private void runStructuralFlush() {
        // Cleared before the snapshot, so a structural op queued after it schedules a new run
        structuralFlushScheduled.set(false);
        runFlushSafely();
    }

    private void runFlushSafely() {
        try {
            flushNow();
        } catch (RuntimeException e) {
            // Never let an exception cancel the periodic task
            logger.log(Level.SEVERE, "Unexpected error in the Slimefun block storage writer", e);
        }
    }

    /**
     * Writes all pending operations to the database in one transaction. Can be called from any
     * thread; concurrent calls are serialized. On failure a warning is logged and all operations
     * stay pending for the next flush.
     */
    public void flushNow() {
        flushLock.lock();

        try {
            flushLocked();
        } finally {
            flushLock.unlock();
        }
    }

    /** The body of a flush. The caller must hold {@code flushLock}. */
    private void flushLocked() {
        List<Map.Entry<BlockKey, PendingOp<BlockRow>>> blockOps = snapshot(blocks);
        List<Map.Entry<BlockKey, PendingOp<InventoryRow>>> inventoryOps = snapshot(inventories);
        List<Map.Entry<String, PendingOp<String>>> universalOps = snapshot(universalInventories);
        List<Map.Entry<ChunkKey, PendingOp<ChunkRow>>> chunkOps = snapshot(chunks);

        int total = blockOps.size() + inventoryOps.size() + universalOps.size() + chunkOps.size();

        if (total == 0) {
            return;
        }

        List<BlockRow> blockUpserts = new ArrayList<>();
        List<BlockKey> blockDeletes = new ArrayList<>();
        split(blockOps, blockUpserts, blockDeletes);

        List<InventoryRow> invUpserts = new ArrayList<>();
        List<BlockKey> invDeletes = new ArrayList<>();
        split(inventoryOps, invUpserts, invDeletes);

        Map<String, String> universalUpserts = new HashMap<>();

        for (Map.Entry<String, PendingOp<String>> entry : universalOps) {
            universalUpserts.put(entry.getKey(), entry.getValue().value);
        }

        List<ChunkRow> chunkUpserts = new ArrayList<>();
        List<ChunkKey> chunkDeletes = new ArrayList<>();
        split(chunkOps, chunkUpserts, chunkDeletes);

        try {
            backend.applyBatch(blockUpserts, blockDeletes, invUpserts, invDeletes, universalUpserts, chunkUpserts, chunkDeletes);
        } catch (SQLException | RuntimeException e) {
            consecutiveFailures++;

            if (consecutiveFailures == 1) {
                logger.log(Level.WARNING, e, () -> "Could not save " + total + " Slimefun block storage changes, they stay queued and will be retried");
            } else {
                logger.log(Level.WARNING, () -> "Could not save Slimefun block storage changes (attempt " + consecutiveFailures + ", " + getPendingCount() + " queued): " + e);
            }

            return;
        }

        if (consecutiveFailures > 0) {
            logger.log(Level.INFO, () -> "Slimefun block storage changes saved again after " + consecutiveFailures + " failed attempt(s)");
            consecutiveFailures = 0;
        }

        removeCommitted(blocks, blockOps);
        removeCommitted(inventories, inventoryOps);
        removeCommitted(universalInventories, universalOps);
        removeCommitted(chunks, chunkOps);
    }

    private static <K, V> List<Map.Entry<K, PendingOp<V>>> snapshot(Map<K, PendingOp<V>> map) {
        List<Map.Entry<K, PendingOp<V>>> entries = new ArrayList<>(map.size());

        for (Map.Entry<K, PendingOp<V>> entry : map.entrySet()) {
            entries.add(new SimpleImmutableEntry<>(entry.getKey(), entry.getValue()));
        }

        return entries;
    }

    private static <K, V> void split(List<Map.Entry<K, PendingOp<V>>> ops, List<V> upserts, List<K> deletes) {
        for (Map.Entry<K, PendingOp<V>> entry : ops) {
            V value = entry.getValue().value;

            if (value == null) {
                deletes.add(entry.getKey());
            } else {
                upserts.add(value);
            }
        }
    }

    private static <K, V> void removeCommitted(Map<K, PendingOp<V>> map, List<Map.Entry<K, PendingOp<V>>> committed) {
        for (Map.Entry<K, PendingOp<V>> entry : committed) {
            // PendingOp has identity equality: a newer entry for the same key is kept
            map.remove(entry.getKey(), entry.getValue());
        }
    }

    /**
     * Stops scheduling flushes, waits up to 30 seconds for a running flush to finish and then flushes
     * all pending operations synchronously on the calling thread. Operations queued afterwards are
     * still recorded, but only written by an explicit {@link #flushNow()}.
     * <p>
     * The final flush never waits forever: if another flush is stuck (e.g. in a JDBC call that does
     * not return), it gives up after a timeout and logs how many changes could not be saved. It also
     * runs if the calling thread was interrupted; the interrupt is restored afterwards.
     */
    public void shutdown() {
        ScheduledThreadPoolExecutor ex;

        synchronized (lifecycleLock) {
            shutdown = true;
            ex = executor;
        }

        if (ex != null) {
            ex.shutdown();

            try {
                if (!ex.awaitTermination(SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                    logger.log(Level.WARNING, "The Slimefun block storage writer did not finish within {0} seconds, interrupting it", SHUTDOWN_TIMEOUT_SECONDS);
                    ex.shutdownNow();
                }
            } catch (InterruptedException e) {
                ex.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }

        structuralFlushScheduled.set(false);

        // An interrupt would make waiting for the lock (and the JDBC driver) fail right away
        boolean interrupted = Thread.interrupted();

        try {
            if (!finalFlush()) {
                return;
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }

        int remaining = getPendingCount();

        if (remaining > 0) {
            logger.log(Level.SEVERE, "{0} Slimefun block storage changes could not be saved during shutdown", remaining);
        }
    }

    /**
     * Runs the final flush of {@link #shutdown()}, waiting at most {@code finalFlushLockTimeoutMs}
     * for the lock.
     *
     * @return Whether the flush ran. If not, a SEVERE message naming the pending changes was logged.
     */
    private boolean finalFlush() {
        boolean locked;

        try {
            locked = flushLock.tryLock(finalFlushLockTimeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            locked = false;
        }

        if (!locked) {
            logger.log(Level.SEVERE, "{0} Slimefun block storage changes could not be saved during shutdown: another flush did not finish its database call within {1} ms",
                new Object[] { getPendingCount(), finalFlushLockTimeoutMs });
            return false;
        }

        try {
            flushLocked();
            return true;
        } finally {
            flushLock.unlock();
        }
    }

    /**
     * Sets how long the final flush of {@link #shutdown()} waits for a flush that is still running.
     *
     * @param timeoutMs
     *            The timeout in milliseconds, {@code >= 0}
     */
    void setFinalFlushLockTimeoutMs(long timeoutMs) {
        if (timeoutMs < 0) {
            throw new IllegalArgumentException("timeoutMs must not be negative: " + timeoutMs);
        }

        this.finalFlushLockTimeoutMs = timeoutMs;
    }

    /**
     * One pending operation. Deliberately not a record: entries are compared by identity when they
     * are removed after a commit.
     */
    private static final class PendingOp<V> {

        // For diagnostics and ordering only: equality is identity on purpose (no record, no seq-based equals)
        private final long seq;
        private final V value;
        private final boolean structural;

        PendingOp(long seq, @Nullable V value, boolean structural) {
            this.seq = seq;
            this.value = value;
            this.structural = structural;
        }

        @Override
        public String toString() {
            return "PendingOp{seq=" + seq + ", " + (value == null ? "delete" : value) + (structural ? ", structural" : "") + '}';
        }
    }

}
