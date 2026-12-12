package io.github.thebusybiscuit.slimefun4.storage.sql;

import java.io.File;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageRecords.BlockKey;
import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageRecords.BlockRow;
import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageRecords.ChunkKey;
import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageRecords.ChunkRow;
import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageRecords.InventoryRow;

class TestBlockStorageWriteQueue {

    private static final long NO_AUTO_FLUSH_MS = TimeUnit.MINUTES.toMillis(10);
    private static final long WAIT_TIMEOUT_MS = 2000;

    @TempDir
    File tempDir;

    private final Logger logger = Logger.getLogger("TestBlockStorageWriteQueue");
    private final List<LogRecord> logRecords = Collections.synchronizedList(new ArrayList<>());
    private final Handler captureHandler = new Handler() {

        @Override
        public void publish(LogRecord logRecord) {
            logRecords.add(logRecord);
        }

        @Override
        public void flush() {}

        @Override
        public void close() {}
    };

    private RecordingBackend backend;
    private BlockStorageWriteQueue queue;
    private ExecutorService testThreads;

    @BeforeEach
    void setUp() throws SQLException {
        // Keep test output clean; warnings are captured and asserted instead
        logger.setUseParentHandlers(false);
        logger.addHandler(captureHandler);
        backend = new RecordingBackend(StorageConfig.sqlite(new File(tempDir, "blocks.db")));
    }

    @AfterEach
    void tearDown() throws InterruptedException {
        try {
            if (backend != null) {
                backend.releaseAll();
            }

            if (queue != null) {
                queue.shutdown();
            }

            if (testThreads != null) {
                testThreads.shutdownNow();
                Assertions.assertTrue(testThreads.awaitTermination(5, TimeUnit.SECONDS));
            }
        } finally {
            if (backend != null) {
                backend.close();
            }

            logger.removeHandler(captureHandler);
            logger.setUseParentHandlers(true);
        }
    }

    private static void waitUntil(BooleanSupplier condition, String message) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(WAIT_TIMEOUT_MS);

        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                Assertions.fail(message);
            }

            Thread.sleep(10);
        }
    }

    private List<BlockRow> blocks(String world) {
        try {
            return backend.loadBlocks(world);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void structuralWriteFlushesWithinDebounceDelay() throws Exception {
        BlockKey key = new BlockKey("world", 1, 64, -1);
        queue = new BlockStorageWriteQueue(backend, 100, NO_AUTO_FLUSH_MS, logger);
        queue.start();

        queue.queueBlockUpsert(key, "ENERGY_REGULATOR", "{\"id\":\"ENERGY_REGULATOR\"}", true);

        waitUntil(() -> !blocks("world").isEmpty(), "Structural write was not flushed by the debounced writer");
        Assertions.assertEquals(List.of(new BlockRow(key, "ENERGY_REGULATOR", "{\"id\":\"ENERGY_REGULATOR\"}")), blocks("world"));
        waitUntil(() -> queue.getPendingCount() == 0, "Flushed entry was not removed from the pending map");

        Thread writer = backend.lastCallThread;
        Assertions.assertNotNull(writer);
        Assertions.assertEquals("Slimefun-Storage-Writer", writer.getName());
        Assertions.assertTrue(writer.isDaemon());

        queue.shutdown();
        writer.join(WAIT_TIMEOUT_MS);
        Assertions.assertFalse(writer.isAlive(), "Writer thread must terminate on shutdown");
    }

    @Test
    void volatileUpsertDoesNotDowngradePendingStructuralFlush() throws Exception {
        BlockKey key = new BlockKey("world", 5, 5, 5);
        queue = new BlockStorageWriteQueue(backend, 100, NO_AUTO_FLUSH_MS, logger);
        queue.start();

        queue.queueBlockUpsert(key, "CAPACITOR", "{\"energy-charge\":\"0\"}", true);
        queue.queueBlockUpsert(key, "CAPACITOR", "{\"energy-charge\":\"100\"}", false);

        waitUntil(() -> blocks("world").equals(List.of(new BlockRow(key, "CAPACITOR", "{\"energy-charge\":\"100\"}"))), "Volatile update replacing a structural op was not flushed with structural urgency");
        waitUntil(() -> queue.getPendingCount() == 0, "Flushed entry was not removed from the pending map");
    }

    @Test
    void deleteAndUpsertForSameKeyCoalesceToLatestOperation() throws Exception {
        BlockKey placedThenBroken = new BlockKey("world", 1, 1, 1);
        BlockKey brokenThenPlaced = new BlockKey("world", 2, 2, 2);
        backend.applyBatch(List.of(new BlockRow(placedThenBroken, "OLD", "{}"), new BlockRow(brokenThenPlaced, "OLD", "{}")), List.of(), List.of(), List.of(), Map.of(), List.of(), List.of());

        queue = new BlockStorageWriteQueue(backend, NO_AUTO_FLUSH_MS, NO_AUTO_FLUSH_MS, logger);

        queue.queueBlockUpsert(placedThenBroken, "NEW", "{}", true);
        queue.queueBlockDelete(placedThenBroken);
        queue.queueBlockDelete(brokenThenPlaced);
        queue.queueBlockUpsert(brokenThenPlaced, "NEW", "{\"n\":2}", true);

        Assertions.assertEquals(2, queue.getPendingCount());
        queue.flushNow();

        Assertions.assertEquals(0, queue.getPendingCount());
        Assertions.assertEquals(List.of(new BlockRow(brokenThenPlaced, "NEW", "{\"n\":2}")), blocks("world"));

        BatchCall batch = backend.calls.get(backend.calls.size() - 1);
        Assertions.assertEquals(List.of(placedThenBroken), batch.blockDeletes());
        Assertions.assertEquals(List.of(new BlockRow(brokenThenPlaced, "NEW", "{\"n\":2}")), batch.blockUpserts());
    }

    @Test
    void rapidPlaceBreakPlaceDuringInFlightFlushKeepsLatestState() throws Exception {
        BlockKey key = new BlockKey("world", 10, 70, 10);
        queue = new BlockStorageWriteQueue(backend, NO_AUTO_FLUSH_MS, NO_AUTO_FLUSH_MS, logger);
        testThreads = Executors.newSingleThreadExecutor();

        queue.queueBlockUpsert(key, "FIRST", "{\"v\":1}", true);
        backend.pauseNextCall();

        Future<?> inFlight = testThreads.submit(queue::flushNow);
        Assertions.assertTrue(backend.entered.await(5, TimeUnit.SECONDS), "Flush never reached applyBatch");

        // break + place again while the first flush is mid-transaction
        queue.queueBlockDelete(key);
        queue.queueBlockUpsert(key, "SECOND", "{\"v\":2}", true);
        Assertions.assertEquals(1, queue.getPendingCount());

        backend.release.countDown();
        inFlight.get(5, TimeUnit.SECONDS);

        Assertions.assertEquals(List.of(new BlockRow(key, "FIRST", "{\"v\":1}")), blocks("world"));
        Assertions.assertEquals(1, queue.getPendingCount(), "The newer write must stay pending after the older flush commits");

        queue.flushNow();

        Assertions.assertEquals(0, queue.getPendingCount());
        Assertions.assertEquals(List.of(new BlockRow(key, "SECOND", "{\"v\":2}")), blocks("world"));
        BatchCall second = backend.calls.get(backend.calls.size() - 1);
        Assertions.assertEquals(List.of(), second.blockDeletes());
        Assertions.assertEquals(List.of(new BlockRow(key, "SECOND", "{\"v\":2}")), second.blockUpserts());
    }

    @Test
    void deleteQueuedDuringInFlightFlushIsNotLost() throws Exception {
        BlockKey key = new BlockKey("world", -3, 12, 8);
        queue = new BlockStorageWriteQueue(backend, NO_AUTO_FLUSH_MS, NO_AUTO_FLUSH_MS, logger);
        testThreads = Executors.newSingleThreadExecutor();

        queue.queueBlockUpsert(key, "PLACED", "{}", true);
        queue.queueInventoryUpsert(key, "PLACED", "slots: {}");
        backend.pauseNextCall();

        Future<?> inFlight = testThreads.submit(queue::flushNow);
        Assertions.assertTrue(backend.entered.await(5, TimeUnit.SECONDS), "Flush never reached applyBatch");

        queue.queueBlockDelete(key);
        queue.queueInventoryDelete(key);

        backend.release.countDown();
        inFlight.get(5, TimeUnit.SECONDS);

        Assertions.assertEquals(1, blocks("world").size());
        Assertions.assertEquals(2, queue.getPendingCount());

        queue.flushNow();

        Assertions.assertEquals(0, queue.getPendingCount());
        Assertions.assertTrue(blocks("world").isEmpty());
        Assertions.assertTrue(backend.loadInventories("world").isEmpty());
    }

    @Test
    void failedFlushPreservesPendingWritesAndRetriesWithoutOverwritingNewerWrites() throws Exception {
        BlockKey a = new BlockKey("world", 1, 2, 3);
        BlockKey b = new BlockKey("world", 4, 5, 6);
        BlockKey removed = new BlockKey("world", 7, 8, 9);
        ChunkKey chunk = new ChunkKey("world", 0, 0);
        backend.applyBatch(List.of(new BlockRow(removed, "OLD", "{}")), List.of(), List.of(), List.of(), Map.of(), List.of(), List.of());

        queue = new BlockStorageWriteQueue(backend, NO_AUTO_FLUSH_MS, NO_AUTO_FLUSH_MS, logger);

        queue.queueBlockUpsert(a, "A", "{\"v\":1}", true);
        queue.queueBlockUpsert(b, "B", "{}", false);
        queue.queueBlockDelete(removed);
        queue.queueChunkUpsert(chunk, "{\"c\":1}");

        // While the failing transaction runs, a newer write for "a" arrives
        backend.failNextCall(() -> queue.queueBlockUpsert(a, "A", "{\"v\":2}", false));
        queue.flushNow();

        Assertions.assertEquals(List.of(new BlockRow(removed, "OLD", "{}")), blocks("world"), "A failed batch must not change the database");
        Assertions.assertEquals(4, queue.getPendingCount(), "A failed batch must keep every pending write");
        Assertions.assertTrue(logRecords.stream().anyMatch(r -> r.getLevel() == Level.WARNING), "A failed flush must log a warning");

        queue.flushNow();

        Assertions.assertEquals(0, queue.getPendingCount());
        List<BlockRow> rows = new ArrayList<>(blocks("world"));
        rows.sort((x, y) -> Integer.compare(x.key().x(), y.key().x()));
        Assertions.assertEquals(List.of(new BlockRow(a, "A", "{\"v\":2}"), new BlockRow(b, "B", "{}")), rows);
        Assertions.assertEquals(List.of(new ChunkRow(chunk, "{\"c\":1}")), backend.loadChunks("world"));
    }

    @Test
    void shutdownFlushesAllPendingVolatileAndStructuralWritesCleanly() throws Exception {
        BlockKey removedBlock = new BlockKey("world", 100, 1, 100);
        BlockKey removedInv = new BlockKey("world", 101, 1, 101);
        ChunkKey removedChunk = new ChunkKey("world", 9, 9);
        backend.applyBatch(List.of(new BlockRow(removedBlock, "OLD", "{}")), List.of(), List.of(new InventoryRow(removedInv, "OLD", "x")), List.of(), Map.of(), List.of(new ChunkRow(removedChunk, "{}")), List.of());

        queue = new BlockStorageWriteQueue(backend, NO_AUTO_FLUSH_MS, NO_AUTO_FLUSH_MS, logger);
        queue.start();

        for (int i = 0; i < 50; i++) {
            queue.queueBlockUpsert(new BlockKey("world", i, 64, 0), "CAPACITOR", "{\"energy-charge\":\"" + i + "\"}", false);
        }

        BlockKey inv = new BlockKey("world", 0, 64, 0);
        ChunkKey chunk = new ChunkKey("world", 1, -1);
        queue.queueBlockDelete(removedBlock);
        queue.queueInventoryUpsert(inv, "CAPACITOR", "slots: {}");
        queue.queueInventoryDelete(removedInv);
        queue.queueUniversalInventoryUpsert("UNIVERSAL", "yaml");
        queue.queueChunkUpsert(chunk, "{\"k\":\"v\"}");
        queue.queueChunkDelete(removedChunk);

        Assertions.assertEquals(56, queue.getPendingCount());
        queue.shutdown();

        Assertions.assertEquals(0, queue.getPendingCount());
        List<BlockRow> rows = blocks("world");
        Assertions.assertEquals(50, rows.size());
        Assertions.assertTrue(rows.stream().noneMatch(r -> r.key().equals(removedBlock)));
        Assertions.assertEquals(List.of(new InventoryRow(inv, "CAPACITOR", "slots: {}")), backend.loadInventories("world"));
        Assertions.assertEquals(Map.of("UNIVERSAL", "yaml"), backend.loadUniversalInventories());
        Assertions.assertEquals(List.of(new ChunkRow(chunk, "{\"k\":\"v\"}")), backend.loadChunks("world"));
    }

    @Test
    void writesQueuedAfterShutdownAreKeptForAFinalFlush() throws Exception {
        BlockKey key = new BlockKey("world", 3, 3, 3);
        queue = new BlockStorageWriteQueue(backend, 0, NO_AUTO_FLUSH_MS, logger);
        queue.start();
        queue.shutdown();

        queue.queueBlockUpsert(key, "LATE", "{}", true);
        Assertions.assertEquals(1, queue.getPendingCount());

        queue.flushNow();
        Assertions.assertEquals(List.of(new BlockRow(key, "LATE", "{}")), blocks("world"));
        Assertions.assertEquals(0, queue.getPendingCount());
    }

    @Test
    void shutdownGivesUpOnTheFinalFlushWhenAStuckFlushHoldsTheLock() throws Exception {
        BlockKey stuck = new BlockKey("world", 20, 64, 20);
        BlockKey late = new BlockKey("world", 21, 64, 21);
        queue = new BlockStorageWriteQueue(backend, NO_AUTO_FLUSH_MS, NO_AUTO_FLUSH_MS, logger);
        queue.setFinalFlushLockTimeoutMs(100);
        testThreads = Executors.newFixedThreadPool(2);

        // Another flush is stuck inside the database call (e.g. a hanging JDBC call)
        queue.queueBlockUpsert(stuck, "STUCK", "{}", true);
        backend.pauseNextCall();
        Future<?> inFlight = testThreads.submit(queue::flushNow);
        Assertions.assertTrue(backend.entered.await(5, TimeUnit.SECONDS), "Flush never reached applyBatch");

        queue.queueBlockUpsert(late, "LATE", "{}", true);

        // Must return instead of waiting for the stuck flush
        Future<?> shutdown = testThreads.submit(queue::shutdown);
        shutdown.get(5, TimeUnit.SECONDS);

        Assertions.assertTrue(logRecords.stream().anyMatch(r -> r.getLevel() == Level.SEVERE && formatted(r).contains("2 Slimefun block storage changes")), "A SEVERE message must name the 2 pending changes");
        Assertions.assertEquals(2, queue.getPendingCount());

        backend.release.countDown();
        inFlight.get(5, TimeUnit.SECONDS);

        // Nothing was dropped: the late write is still queued for an explicit flush
        queue.flushNow();
        Assertions.assertEquals(0, queue.getPendingCount());
        Assertions.assertEquals(2, blocks("world").size());
    }

    @Test
    void shutdownStillFlushesWhenTheCallingThreadIsInterruptedAndKeepsTheInterrupt() throws Exception {
        BlockKey key = new BlockKey("world", 30, 64, 30);
        queue = new BlockStorageWriteQueue(backend, NO_AUTO_FLUSH_MS, NO_AUTO_FLUSH_MS, logger);
        queue.start();
        queue.queueBlockUpsert(key, "INTERRUPTED", "{}", true);

        Thread.currentThread().interrupt();
        boolean stillInterrupted;

        try {
            queue.shutdown();
        } finally {
            // Also clears the flag again, so it does not leak into other tests
            stillInterrupted = Thread.interrupted();
        }

        Assertions.assertTrue(stillInterrupted, "The interrupt must be restored after the final flush");
        Assertions.assertEquals(0, queue.getPendingCount());
        Assertions.assertEquals(List.of(new BlockRow(key, "INTERRUPTED", "{}")), blocks("world"));
    }

    private static String formatted(LogRecord logRecord) {
        return new java.util.logging.SimpleFormatter().formatMessage(logRecord);
    }

    @Test
    void nullArgumentsAreRejectedAtTheQueueCallAndNeverQueued() throws Exception {
        BlockKey key = new BlockKey("world", 1, 1, 1);
        BlockKey nullWorld = new BlockKey(null, 1, 1, 1);
        ChunkKey chunk = new ChunkKey("world", 0, 0);
        ChunkKey nullWorldChunk = new ChunkKey(null, 0, 0);
        queue = new BlockStorageWriteQueue(backend, NO_AUTO_FLUSH_MS, NO_AUTO_FLUSH_MS, logger);

        List<Runnable> invalidCalls = List.of(
            () -> queue.queueBlockUpsert(null, "ID", "{}", true),
            () -> queue.queueBlockUpsert(nullWorld, "ID", "{}", true),
            () -> queue.queueBlockUpsert(key, null, "{}", true),
            () -> queue.queueBlockUpsert(key, "ID", null, false),
            () -> queue.queueBlockDelete(null),
            () -> queue.queueBlockDelete(nullWorld),
            () -> queue.queueInventoryUpsert(null, "ID", "yaml"),
            () -> queue.queueInventoryUpsert(nullWorld, "ID", "yaml"),
            () -> queue.queueInventoryUpsert(key, null, "yaml"),
            () -> queue.queueInventoryUpsert(key, "ID", null),
            () -> queue.queueInventoryDelete(null),
            () -> queue.queueInventoryDelete(nullWorld),
            () -> queue.queueUniversalInventoryUpsert(null, "yaml"),
            () -> queue.queueUniversalInventoryUpsert("ID", null),
            () -> queue.queueChunkUpsert(null, "{}"),
            () -> queue.queueChunkUpsert(nullWorldChunk, "{}"),
            () -> queue.queueChunkUpsert(chunk, null),
            () -> queue.queueChunkDelete(null),
            () -> queue.queueChunkDelete(nullWorldChunk)
        );

        for (int i = 0; i < invalidCalls.size(); i++) {
            Assertions.assertThrows(NullPointerException.class, invalidCalls.get(i)::run, "Invalid call #" + i + " was accepted");
            Assertions.assertEquals(0, queue.getPendingCount(), "Invalid call #" + i + " entered the pending maps");
        }

        // Saving keeps working: no invalid entry poisons later batches
        queue.queueBlockUpsert(key, "ID", "{}", true);
        queue.flushNow();
        Assertions.assertEquals(0, queue.getPendingCount());
        Assertions.assertEquals(List.of(new BlockRow(key, "ID", "{}")), blocks("world"));
        Assertions.assertTrue(logRecords.stream().noneMatch(r -> r.getLevel().intValue() >= Level.WARNING.intValue()));
    }

    private record BatchCall(List<BlockRow> blockUpserts, List<BlockKey> blockDeletes) {}

    /**
     * A real SQLite backend that records calls and can pause or fail on demand.
     */
    private static class RecordingBackend extends SqlBlockStorageBackend {

        final List<BatchCall> calls = Collections.synchronizedList(new ArrayList<>());
        volatile Thread lastCallThread;

        volatile CountDownLatch entered = new CountDownLatch(1);
        volatile CountDownLatch release = new CountDownLatch(0);
        private volatile boolean pauseNext;
        private volatile Runnable failNext;

        RecordingBackend(StorageConfig config) throws SQLException {
            super(config);
        }

        void pauseNextCall() {
            entered = new CountDownLatch(1);
            release = new CountDownLatch(1);
            pauseNext = true;
        }

        void failNextCall(Runnable duringFailedAttempt) {
            failNext = duringFailedAttempt;
        }

        void releaseAll() {
            release.countDown();
        }

        @Override
        public void applyBatch(List<BlockRow> blockUpserts, List<BlockKey> blockDeletes, List<InventoryRow> invUpserts, List<BlockKey> invDeletes, Map<String, String> universalUpserts, List<ChunkRow> chunkUpserts, List<ChunkKey> chunkDeletes) throws SQLException {
            lastCallThread = Thread.currentThread();
            calls.add(new BatchCall(List.copyOf(blockUpserts), List.copyOf(blockDeletes)));

            if (pauseNext) {
                pauseNext = false;
                entered.countDown();

                try {
                    if (!release.await(10, TimeUnit.SECONDS)) {
                        throw new SQLException("Test never released the paused batch");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new SQLException("Interrupted while paused", e);
                }
            }

            Runnable fail = failNext;

            if (fail != null) {
                failNext = null;
                fail.run();
                throw new SQLException("Simulated transient database failure");
            }

            super.applyBatch(blockUpserts, blockDeletes, invUpserts, invDeletes, universalUpserts, chunkUpserts, chunkDeletes);
        }
    }

}
