package org.pinnaclesmp.fragguard;

import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Issue #216: real serialized SQLite worker under disposable synthetic load.
 * This test intentionally does not model an actual Paper server or host quota.
 */
@Tag("maintenance-fault")
class IsolatedMaintenanceQueueStressTest {
    @TempDir Path scratch;

    private static final UUID WORLD_ID =
            UUID.fromString("dd3e1ddd-d31b-4fb6-92eb-e5b1600f88e2");
    private static final UUID ACTOR_ID =
            UUID.fromString("3d133bf1-335d-4ce2-a177-4c41dc04f2d7");

    @Test
    void twentyThousandQueuedRequiredHistoryEventsDrainBeforeFrozenBarrier()
            throws Exception {
        Path folder = scratch.resolve("writes");
        Database writer = newWriter(folder, 250, 2000);
        try {
            long timestamp = System.currentTimeMillis();
            List<CompletableFuture<List<Long>>> accepted = new ArrayList<>();
            for (int batch = 0; batch < 40; batch++) {
                accepted.add(writer.insertRequiredAsync(changes(
                        timestamp, batch * 500, 500)));
            }
            // The barrier must follow all admitted futures, without allowing
            // their transactions to escape after SQLite becomes query_only.
            long initialGeneration = writer.maintenanceObservationGeneration();
            writer.freezeForMaintenanceAsync().get(120, TimeUnit.SECONDS);
            assertTrue(writer.maintenanceObservationGeneration() > initialGeneration);
            CompletableFuture.allOf(accepted.toArray(CompletableFuture[]::new))
                    .get(120, TimeUnit.SECONDS);
            assertTrue(writer.maintenanceFullyFrozen());
            assertEquals(0, writer.inFlightWrites());
            assertEquals(0, writer.health().queuedWrites());
            assertEquals(0, writer.health().droppedWrites());
            assertEquals(20_000, rows(folder));
            assertThrows(Exception.class, () -> writer.insertRequiredAsync(
                    changes(timestamp, 30_000, 1)).join());
            writer.insertAsync(changes(timestamp, 30_001, 1).getFirst());
            assertEquals(1, writer.intentionallyUnloggedDuringMaintenance());
            assertEquals(20_000, rows(folder));

            long frozenGeneration = writer.maintenanceObservationGeneration();
            writer.resumeWritesAfterCancellationAsync().get(30, TimeUnit.SECONDS);
            assertTrue(writer.maintenanceObservationGeneration() > frozenGeneration);
            writer.insertRequiredAsync(changes(timestamp, 40_000, 1))
                    .get(30, TimeUnit.SECONDS);
            assertEquals(20_001, rows(folder));
            assertEquals(0, writer.health().droppedWrites());
            System.out.println("FG #216 write-barrier PASS: accepted=20000"
                    + " persistedAfterFreeze=20000 suppressed=1 resumed=1");
        } finally {
            writer.shutdown();
        }
    }

    @Test
    void twoThousandCleanupBatchesPauseAndResumeWithoutDeletingRecentHistory()
            throws Exception {
        Path folder = scratch.resolve("cleanup");
        Database writer = newWriter(folder, 10, 2000);
        try {
            long now = System.currentTimeMillis();
            long old = now - TimeUnit.DAYS.toMillis(31);
            long recent = now - TimeUnit.DAYS.toMillis(29);
            for (int batch = 0; batch < 40; batch++) {
                writer.insertRequiredAsync(changes(old, batch * 500, 500))
                        .get(30, TimeUnit.SECONDS);
            }
            writer.insertRequiredAsync(changes(recent, 30_000, 5))
                    .get(30, TimeUnit.SECONDS);
            assertEquals(20_005, rows(folder));

            writer.pauseBackgroundMutationsForMaintenanceAsync()
                    .get(30, TimeUnit.SECONDS);
            var paused = writer.cleanupOldRecordsAsync(30, 30)
                    .get(30, TimeUnit.SECONDS);
            assertTrue(paused.pausedForMaintenance());
            assertEquals(0, paused.blockRecordsDeleted());
            writer.freezeForMaintenanceAsync().get(30, TimeUnit.SECONDS);
            assertTrue(writer.cleanupOldRecordsAsync(30, 30)
                    .get(30, TimeUnit.SECONDS).pausedForMaintenance());
            assertEquals(20_005, rows(folder), "Freeze cannot delete a stale backlog");

            writer.resumeWritesAfterCancellationAsync().get(30, TimeUnit.SECONDS);
            var first = writer.cleanupOldRecordsAsync(30, 30)
                    .get(240, TimeUnit.SECONDS);
            assertFalse(first.pausedForMaintenance());
            assertEquals(20_000L, first.blockRecordsDeleted());
            assertEquals(2_000, first.batchesProcessed(),
                    "Cleanup must be bounded to 2,000 committed batches");
            assertTrue(first.batchBudgetReached());
            assertEquals(5, rows(folder), "Recent changes survive the 30-day boundary");

            var rest = writer.cleanupOldRecordsAsync(30, 30)
                    .get(30, TimeUnit.SECONDS);
            assertEquals(0, rest.blockRecordsDeleted());
            assertEquals(5, rows(folder));
            System.out.println("FG #216 retention PASS: deferred=20000"
                    + " deleted=20000 batches=2000 retainedRecent=5");
        } finally {
            writer.shutdown();
        }
    }

    private Database newWriter(Path folder, int cleanupBatch, int cleanupMax)
            throws Exception {
        JavaPlugin plugin = mock(JavaPlugin.class);
        Server server = mock(Server.class);
        World world = mock(World.class);
        YamlConfiguration config = new YamlConfiguration();
        config.set("database-write-queue-capacity", 4096);
        config.set("database-write-batch-size", 64);
        config.set("database-operation-queue-capacity", 4096);
        config.set("database-query-timeout-seconds", 20);
        config.set("database-retention-cleanup-batch-size", cleanupBatch);
        config.set("database-retention-cleanup-max-batches-per-run", cleanupMax);
        when(plugin.getDataFolder()).thenReturn(folder.toFile());
        when(plugin.getConfig()).thenReturn(config);
        when(plugin.getServer()).thenReturn(server);
        when(plugin.getLogger()).thenReturn(
                Logger.getLogger("FG216-Isolated-Stress"));
        when(server.getWorld("world")).thenReturn(world);
        when(server.getWorlds()).thenReturn(List.of(world));
        when(server.getCurrentTick()).thenReturn(225);
        when(world.getUID()).thenReturn(WORLD_ID);
        when(world.getName()).thenReturn("world");
        Database database = new Database(plugin);
        database.init();
        return database;
    }

    private static List<BlockChange> changes(long happenedAt, int start, int count) {
        List<BlockChange> out = new ArrayList<>(count);
        for (int n = 0; n < count; n++) {
            int x = start + n;
            out.add(new BlockChange(happenedAt, x, ACTOR_ID.toString(),
                    "SyntheticOperator", "world", x, 70, 10, ChangeAction.PLACE,
                    "minecraft:air", "minecraft:stone"));
        }
        return out;
    }

    private static long rows(Path folder) throws Exception {
        Class.forName("org.sqlite.JDBC");
        try (Connection sql = DriverManager.getConnection(
                "jdbc:sqlite:" + folder.resolve("fragguard.db"));
             Statement statement = sql.createStatement();
             ResultSet result = statement.executeQuery(
                     "SELECT COUNT(*) FROM block_changes")) {
            assertTrue(result.next());
            return result.getLong(1);
        }
    }
}
