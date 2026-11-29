package org.pinnaclesmp.fragguard;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #216: Simulates an unclean JVM death in the persisted COMPACTING and VERIFYING
 * phases. This uses a real disposable SQLite database, but does not pretend
 * to reproduce a running Paper host or an OS crash during VACUUM's own I/O.
 */
@Tag("maintenance-fault")
class IsolatedMaintenanceLifecycleDeathTest {
    @TempDir Path root;

    private static final UUID ADMIN =
            UUID.fromString("c622e51f-7c14-4529-aa2a-02f023224d5d");
    private static final String CANDIDATE = "fragguard-compact-interrupted.db";

    @Test
    void hardKilledJvmCannotPromoteCompactingOrVerifyingState() throws Exception {
        String runtime = System.getProperty("fg.test.runtimeClasspath");
        assertNotNull(runtime, "Gradle must supply the test runtime classpath");

        for (MaintenancePhase interruption : List.of(
                MaintenancePhase.COMPACTING, MaintenancePhase.VERIFYING)) {
            Path folder = root.resolve(interruption.name());
            Files.createDirectories(folder);
            Path original = DatabaseDeepDiagnosticsTest.seededDatabase(folder, 12);
            Path candidateFolder = folder.resolve("compaction-candidates");
            Files.createDirectories(candidateFolder);
            Path candidate = candidateFolder.resolve(CANDIDATE);

            // A saved partial candidate is intentionally untrusted, even when
            // its bytes happen to be an intact copy of the original.
            Files.copy(original, candidate, StandardCopyOption.COPY_ATTRIBUTES);
            String originalHash = OnlineDatabaseCompaction.fileSha256(original);
            String candidateHash = OnlineDatabaseCompaction.fileSha256(candidate);
            Path java = Path.of(System.getProperty("java.home"), "bin", "java");
            Process child = new ProcessBuilder(
                    java.toString(), "--enable-native-access=ALL-UNNAMED",
                    "--illegal-native-access=deny", "-cp", runtime,
                    CrashWorker.class.getName(), folder.toString(), interruption.name())
                    .redirectErrorStream(true)
                    .start();
            if (!child.waitFor(90, TimeUnit.SECONDS)) {
                child.destroyForcibly();
                fail("Disposable maintenance child exceeded deadline");
            }
            String log = new String(child.getInputStream().readAllBytes(),
                    StandardCharsets.UTF_8);
            assertEquals(79, child.exitValue(), "Child must halt at " + interruption + ": " + log);

            try (MaintenanceCoordinator recovered = MaintenanceCoordinator.open(folder)) {
                assertEquals(MaintenancePhase.FAILED, recovered.snapshot().phase(),
                        "Interrupted unverified state must never auto-promote");
                assertTrue(recovered.blocksNewJobs(),
                        "Do not permit new rollback or write work after an uncertain restart");
                assertEquals(CANDIDATE, recovered.snapshot().candidateFile());
                assertThrows(Exception.class, () -> recovered.finishVerifiedActivation().join());
                assertFalse(AutomaticCompactionActivation.hasJournal(
                        folder, recovered.snapshot()));
                assertEquals(originalHash, OnlineDatabaseCompaction.fileSha256(original));
                assertEquals(candidateHash, OnlineDatabaseCompaction.fileSha256(candidate));
                try (var entries = Files.list(folder)) {
                    assertFalse(entries.anyMatch(f ->
                            f.getFileName().toString().startsWith("fragguard-original-")),
                            "The original must not move without a clean shutdown receipt");
                }
            }
            // A second process opening the durable failed state must also fail closed.
            try (MaintenanceCoordinator again = MaintenanceCoordinator.open(folder)) {
                assertEquals(MaintenancePhase.FAILED, again.snapshot().phase());
                assertTrue(again.blocksNewJobs());
            }
            System.out.println("FG #216 lifecycle hard-kill PASS: phase=" + interruption
                    + " historySeedRows=12 candidateUntrusted=true");
        }
    }

    /** Terminate outside shutdown hooks to model an ungraceful stopped host. */
    public static final class CrashWorker {
        public static void main(String[] args) throws Exception {
            Path folder = Path.of(args[0]);
            MaintenancePhase stopIn = MaintenancePhase.valueOf(args[1]);
            long now = System.currentTimeMillis();
            try (MaintenanceCoordinator state = MaintenanceCoordinator.open(folder)) {
                state.schedule(ADMIN, now - 2_000, now - 1_000, MaintenancePolicy.STRICT)
                        .get(30, TimeUnit.SECONDS);
                state.activate().get(30, TimeUnit.SECONDS);
                state.beginCompaction(CANDIDATE).get(30, TimeUnit.SECONDS);
                if (stopIn == MaintenancePhase.VERIFYING) {
                    state.recordSnapshotCutoff(now).get(30, TimeUnit.SECONDS);
                    state.beginVerification().get(30, TimeUnit.SECONDS);
                }
                if (state.snapshot().phase() != stopIn) System.exit(78);
                Runtime.getRuntime().halt(79);
            }
        }
    }
}
