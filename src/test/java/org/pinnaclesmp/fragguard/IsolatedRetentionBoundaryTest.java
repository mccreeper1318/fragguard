package org.pinnaclesmp.fragguard;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.*;

/** #216: inclusive/exclusive 30-day cutoff and pending undo audit safety. */
@Tag("maintenance-fault")
class IsolatedRetentionBoundaryTest {
    @TempDir Path root;

    @Test
    void exactThirtyDayCutoffIsKeptAndPendingOldAuditIsNeverRemoved()
            throws Exception {
        Path database = DatabaseDeepDiagnosticsTest.seededDatabase(root, 0);
        long cutoff = 1_800_000_000_000L;
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database)) {
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT INTO block_changes (
                      happened_at, actor_uuid, actor_name, world, world_uuid,
                      x, y, z, chunk_x, chunk_z, action, before_data,
                      after_data, rollback_pending
                    ) VALUES (?, 'synthetic-actor', 'synthetic', 'world',
                              'synthetic-world', ?, 64, 0, 0, 0, 'PLACE',
                              'minecraft:air', 'minecraft:stone', ?)
                    """)) {
                long[] times = {cutoff - 1_000L, cutoff - 1L,
                        cutoff, cutoff + 1L, cutoff - 500L};
                for (int i = 0; i < times.length; i++) {
                    insert.setLong(1, times[i]);
                    insert.setInt(2, i);
                    insert.setInt(3, i == 4 ? 1 : 0);
                    insert.addBatch();
                }
                insert.executeBatch();
            }
            connection.setAutoCommit(false);
            var first = RetentionCleanupBatcher.deleteExpiredHistory(
                    connection, cutoff, 10);
            connection.commit();
            assertEquals(2, first.blocksDeleted(),
                    "Only strictly older, nonpending history is eligible");
            assertEquals(3, count(connection, "SELECT COUNT(*) FROM block_changes"));
            assertEquals(1, count(connection,
                    "SELECT COUNT(*) FROM block_changes WHERE happened_at = " + cutoff),
                    "A record stamped at the exact 30-day cutoff is not expired");
            assertEquals(1, count(connection,
                    "SELECT COUNT(*) FROM block_changes WHERE happened_at = " + (cutoff + 1)),
                    "A recent block must be preserved");
            assertEquals(1, count(connection,
                    "SELECT COUNT(*) FROM block_changes WHERE rollback_pending = 1"),
                    "Pending undo-linked history must be preserved even if expired");
            var second = RetentionCleanupBatcher.deleteExpiredHistory(
                    connection, cutoff, 10);
            connection.commit();
            assertEquals(0, second.blocksDeleted());
            connection.setAutoCommit(true);
        }
    }

    private static long count(Connection connection, String query) throws Exception {
        try (Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery(query)) {
            assertTrue(rows.next());
            return rows.getLong(1);
        }
    }
}
