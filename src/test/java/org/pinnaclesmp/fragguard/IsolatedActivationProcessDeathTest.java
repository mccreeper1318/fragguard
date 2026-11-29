package org.pinnaclesmp.fragguard;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Issue #216: genuine subprocess termination at the filesystem rename
 * boundaries, plus fail-closed mutation checks. Only disposable JUnit files
 * are involved. No Paper instance or production database is used.
 */
@Tag("maintenance-fault")
class IsolatedActivationProcessDeathTest {
    @TempDir Path scratch;

    @Test
    void actualJvmDeathAtEveryFileMoveRecoversWithoutMixingSidecars() throws Exception {
        for (AutomaticCompactionActivation.Step killAfter : List.of(
                AutomaticCompactionActivation.Step.ORIGINAL_BACKED_UP,
                AutomaticCompactionActivation.Step.WAL_BACKED_UP,
                AutomaticCompactionActivation.Step.SHM_BACKED_UP,
                AutomaticCompactionActivation.Step.CANDIDATE_INSTALLED)) {
            Path folder = scratch.resolve("killed-" + killAfter);
            prepare(folder);
            Path expectedBackup;
            String operationId;
            try (MaintenanceCoordinator existing = MaintenanceCoordinator.open(folder)) {
                operationId = existing.snapshot().operationId();
                expectedBackup = folder.resolve(
                        CompactionActivation.backupName(existing.snapshot()));
            }

            String classpath = System.getProperty("fg.test.runtimeClasspath");
            assertNotNull(classpath,
                    "Gradle must supply the complete isolated test runtime classpath");
            Path java = Path.of(System.getProperty("java.home"), "bin", "java");
            Process child = new ProcessBuilder(
                    java.toString(), "--enable-native-access=ALL-UNNAMED",
                    "--illegal-native-access=deny", "-cp", classpath,
                    CrashWorker.class.getName(), folder.toString(), killAfter.name())
                    .redirectErrorStream(true)
                    .start();
            if (!child.waitFor(90, TimeUnit.SECONDS)) {
                child.destroyForcibly();
                fail("Disposable activation child exceeded the test deadline at " + killAfter);
            }
            String childLog = new String(
                    child.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertEquals(73, child.exitValue(),
                    "Child must actually halt after the selected move: " + childLog);

            // A freshly opened state and the ordinary startup code reconstruct
            // state from disk. Nothing is repaired by hand or from process memory.
            try (MaintenanceCoordinator resumed = MaintenanceCoordinator.open(folder)) {
                var state = resumed.snapshot();
                assertEquals(operationId, state.operationId());
                assertEquals(MaintenancePhase.READY_TO_SWAP, state.phase());
                AutomaticCompactionActivation.activateBeforeDatabaseOpen(folder, state);
                AutomaticCompactionActivation.activateBeforeDatabaseOpen(folder, state);
                assertEquals(9L, CompactionActivation.verifyInstalled(folder, state)
                        .verifiedRows(), "All original history/undo/chunk rows survive");
                assertTrue(Files.isRegularFile(expectedBackup));
                assertTrue(Files.isRegularFile(Path.of(expectedBackup + "-wal")));
                assertTrue(Files.isRegularFile(Path.of(expectedBackup + "-shm")));
                assertFalse(Files.exists(folder.resolve("fragguard.db-wal")));
                assertFalse(Files.exists(folder.resolve("fragguard.db-shm")));
            }
            System.out.println("FG #216 real-JVM-death PASS at " + killAfter
                    + " operation=" + operationId + " syntheticRows=9");
        }
    }

    @Test
    void corruptedCandidateFailsBeforeAnyOriginalMove() throws Exception {
        Path folder = scratch.resolve("candidate-corrupt");
        prepare(folder);
        try (MaintenanceCoordinator resumed = MaintenanceCoordinator.open(folder)) {
            var state = resumed.snapshot();
            Path original = folder.resolve("fragguard.db");
            Path candidate = folder.resolve("compaction-candidates")
                    .resolve(state.candidateFile());
            String sourceDigest = OnlineDatabaseCompaction.fileSha256(original);
            byte[] candidateBytes = Files.readAllBytes(candidate);
            candidateBytes[0] ^= (byte) 0x7f;
            Files.write(candidate, candidateBytes);
            assertThrows(IOException.class, () ->
                    AutomaticCompactionActivation.activateBeforeDatabaseOpen(folder, state));
            assertEquals(sourceDigest, OnlineDatabaseCompaction.fileSha256(original));
            assertFalse(Files.exists(folder.resolve(CompactionActivation.backupName(state))));
            assertFalse(AutomaticCompactionActivation.hasJournal(folder, state));
            assertTrue(Files.isRegularFile(candidate), "Retain the rejected copy for diagnosis");
        }
    }

    @Test
    void alteredWalAndUntrustedOriginalBackupFailClosed() throws Exception {
        Path folder = scratch.resolve("changed-sidecar");
        prepare(folder);
        try (MaintenanceCoordinator resumed = MaintenanceCoordinator.open(folder)) {
            var state = resumed.snapshot();
            Path wal = folder.resolve("fragguard.db-wal");
            Files.write(wal, new byte[] { 1, 2, 3 });
            assertThrows(IOException.class, () ->
                    AutomaticCompactionActivation.activateBeforeDatabaseOpen(folder, state));
            assertTrue(Files.isRegularFile(folder.resolve("fragguard.db")));
            assertFalse(AutomaticCompactionActivation.hasJournal(folder, state));
            assertArrayEquals(new byte[] { 1, 2, 3 }, Files.readAllBytes(wal));
        }
    }

    @Test
    void corruptInstalledFileAfterInterruptedMoveNeverErasesOriginalBackup()
            throws Exception {
        Path folder = scratch.resolve("corrupt-installed");
        prepare(folder);
        try (MaintenanceCoordinator resumed = MaintenanceCoordinator.open(folder)) {
            var state = resumed.snapshot();
            assertThrows(IOException.class, () ->
                    AutomaticCompactionActivation.activateBeforeDatabaseOpen(
                            folder, state, moved -> {
                                if (moved == AutomaticCompactionActivation.Step.CANDIDATE_INSTALLED) {
                                    throw new IOException("injected interruption");
                                }
                            }));
            Path backup = folder.resolve(CompactionActivation.backupName(state));
            Path installed = folder.resolve("fragguard.db");
            String originalSha = OnlineDatabaseCompaction.fileSha256(backup);
            byte[] installedBytes = Files.readAllBytes(installed);
            installedBytes[0] ^= (byte) 0x7f;
            Files.write(installed, installedBytes);
            assertThrows(IOException.class, () ->
                    AutomaticCompactionActivation.activateBeforeDatabaseOpen(folder, state));
            assertThrows(Exception.class, () -> CompactionActivation.verifyInstalled(folder, state));
            assertEquals(originalSha, OnlineDatabaseCompaction.fileSha256(backup));
            assertTrue(AutomaticCompactionActivation.hasJournal(folder, state));
            assertEquals(MaintenancePhase.READY_TO_SWAP, state.phase());
        }
    }

    private static void prepare(Path folder) throws Exception {
        Files.createDirectories(folder);
        try (var job = new CompactionReplacementPolicyTest.Setup(folder,
                MaintenancePolicy.STRICT, 6)) {
            job.policy.prepare(job.operator, "").get(90, TimeUnit.SECONDS);
            assertTrue(job.policy.validateBeforeStoppingWriter()
                    .get(30, TimeUnit.SECONDS));
            assertTrue(job.policy.finalizeStrictAfterShutdown(true, true, true)
                    .get(30, TimeUnit.SECONDS).approved());
            assertEquals(MaintenancePhase.READY_TO_SWAP, job.state.snapshot().phase());
            // Authenticated, matching empty checkpointed sidecars exercise
            // both additional file moves without fabricating live WAL frames.
            Files.write(folder.resolve("fragguard.db-wal"), new byte[0]);
            Files.write(folder.resolve("fragguard.db-shm"), new byte[0]);
            CompactionActivation.recordCleanShutdown(
                    folder, job.state.snapshot(), true, job.policy.finalizedStrictProof());
        }
    }

    /** Separate JVM: halt() intentionally bypasses shutdown hooks and finally. */
    public static final class CrashWorker {
        public static void main(String[] arguments) throws Exception {
            Path folder = Path.of(arguments[0]);
            var killAfter = AutomaticCompactionActivation.Step.valueOf(arguments[1]);
            try (MaintenanceCoordinator resumed = MaintenanceCoordinator.open(folder)) {
                AutomaticCompactionActivation.activateBeforeDatabaseOpen(
                        folder, resumed.snapshot(), moved -> {
                            if (moved == killAfter) {
                                Runtime.getRuntime().halt(73);
                            }
                        });
            }
            System.exit(74); // The requested crash hook was not reached.
        }
    }
}
