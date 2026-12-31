package org.pinnaclesmp.fragguard;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MaintenanceFilesTest {
    private static final UUID OPERATOR = UUID.randomUUID();
    @TempDir Path root;

    @Test
    void durableMovesSupportUnicodePathsAndNeverOverwriteRecoveryComponents() throws Exception {
        Path directory = root.resolve("maintenance test é雪");
        MaintenanceFiles.createDirectory(directory);
        MaintenanceFiles.preflight(directory);
        Path original = Files.writeString(directory.resolve("original"), "preserve");
        Path candidate = Files.writeString(directory.resolve("new"), "new");
        assertThrows(IOException.class, () -> MaintenanceFiles.move(candidate, original, false));
        assertEquals("preserve", Files.readString(original));
        assertEquals("new", Files.readString(candidate));
        MaintenanceFiles.move(candidate, original, true);
        assertEquals("new", Files.readString(original));
        assertFalse(Files.exists(candidate));
    }

    @Test
    void capacityConsentCannotBypassFailedDurabilityCheck() throws Exception {
        Path source = DatabaseDeepDiagnosticsTest.seededDatabase(root, 6);
        String hash = OnlineDatabaseCompaction.fileSha256(source);
        var log = new ArrayList<String>();
        var store = new MaintenanceStateStore(root, path -> {
            throw new java.nio.file.AccessDeniedException("simulated protected storage");
        });
        var vacuum = mock(OnlineDatabaseCompaction.class);
        var verifier = mock(CompactionCandidateVerifier.class);
        var policy = mock(CompactionReplacementPolicy.class);
        try (var state = MaintenanceCoordinator.open(store, log::add);
             var storage = new CompactionStoragePreflight(root);
             var workflow = new AutomaticMaintenanceWorkflow(root, state, storage, vacuum,
                     verifier, policy,
                     () -> new CompactionStoragePreflight.Evidence(null, null, 256, false),
                     () -> 30, () -> true, Runnable::run,
                     (id, mode) -> fail("Never request shutdown"), log::add)) {
            assertEquals(AutomaticMaintenanceWorkflow.ResultType.NEEDS_CAPACITY_ACK,
                    workflow.start(OPERATOR, ignored -> { }, false).join().type());
            var result = workflow.start(OPERATOR, ignored -> { }, true).join();
            assertEquals(AutomaticMaintenanceWorkflow.ResultType.REFUSED, result.type());
            assertTrue(result.detail().contains("before replacement"), result.detail());
            assertTrue(log.stream().anyMatch(line -> line.contains("AccessDeniedException")
                    && line.contains("filesystem=") && line.contains("simulated protected storage")));
            assertFalse(state.blocksNewJobs());
            assertEquals(MaintenancePhase.IDLE, state.snapshot().phase());
            assertFalse(Files.exists(root.resolve("maintenance-state.properties")));
            assertEquals(hash, OnlineDatabaseCompaction.fileSha256(source));
            verifyNoInteractions(vacuum, verifier, policy);
        }
    }

    @Test
    void interruptedReplacementKeepsPreviousStateOrRecoversVisibleCountdown() throws Exception {
        var store = new MaintenanceStateStore(root);
        store.save(MaintenanceSnapshot.idle());
        Path file = root.resolve("maintenance-state.properties");
        byte[] previous = Files.readAllBytes(file);
        var refused = new MaintenanceStateStore(root, directory -> {
            throw new IOException("simulated pre-write refusal");
        });
        assertThrows(IOException.class, () -> refused.save(MaintenanceSnapshot.scheduled(
                OPERATOR, 1000, 2000, MaintenancePolicy.STRICT)));
        assertArrayEquals(previous, Files.readAllBytes(file));

        var calls = new AtomicInteger();
        var log = new ArrayList<String>();
        var interrupted = new MaintenanceStateStore(root, directory -> {
            if (calls.incrementAndGet() == 2) throw new IOException("simulated after rename");
        });
        try (var state = MaintenanceCoordinator.open(interrupted, log::add)) {
            var failure = assertThrows(CompletionException.class, () ->
                    state.schedule(OPERATOR, 1000, 2000, MaintenancePolicy.STRICT).join());
            assertInstanceOf(MaintenanceStateStore.UncertainDurabilityException.class, failure.getCause());
            assertTrue(log.stream().anyMatch(line -> line.contains("uncertain")
                    && line.contains("simulated after rename") && line.contains("filesystem=")));
            assertTrue(state.blocksNewJobs());
            assertEquals(MaintenancePhase.IDLE, state.snapshot().phase());
            assertEquals(MaintenancePhase.COUNTDOWN, store.load().phase());
        }
        try (var restarted = MaintenanceCoordinator.open(root)) {
            assertEquals(MaintenancePhase.CANCELLED, restarted.snapshot().phase());
            assertEquals(restarted.snapshot(), store.load());
            assertFalse(restarted.blocksNewJobs());
            assertFalse(Files.exists(root.resolve("fragguard.db")));
        }
    }
}
