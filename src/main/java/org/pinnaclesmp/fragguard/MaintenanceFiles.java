package org.pinnaclesmp.fragguard;

import java.io.File;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

/** Durable publication for forced metadata, closed SQLite components and archives. */
final class MaintenanceFiles {
    private static final boolean WINDOWS = File.separatorChar == '\\';

    private MaintenanceFiles() { }

    static void preflight(Path directory) throws IOException {
        if (WINDOWS) {
            WindowsMaintenanceFiles.check(directory);
        } else {
            syncDirectory(directory);
        }
    }

    private static void syncDirectory(Path directory) throws IOException {
        try (FileChannel channel = FileChannel.open(directory, StandardOpenOption.READ)) {
            channel.force(true);
        }
    }

    static void createDirectory(Path directory) throws IOException {
        Path parent = directory.getParent();
        if (WINDOWS) {
            // Publish the new directory entry with the same write-through barrier.
            preflight(parent);
            Path staged = Files.createTempDirectory(parent, ".fg-directory-");
            try {
                move(staged, directory, false);
            } catch (IOException failure) {
                try {
                    Files.deleteIfExists(staged);
                } catch (IOException cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
        } else {
            Files.createDirectory(directory);
            syncDirectory(parent);
        }
    }

    // Never retry a failed move using a copy, delete or non-atomic overwrite.
    static void move(Path source, Path target, boolean replace) throws IOException {
        if (!replace && !Files.notExists(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new FileAlreadyExistsException(target.toString());
        }
        if (WINDOWS) {
            WindowsMaintenanceFiles.move(source, target, replace);
            return;
        }
        if (replace) {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } else {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
        }
        syncDirectory(target.getParent());
        if (!source.getParent().equals(target.getParent())) {
            syncDirectory(source.getParent());
        }
    }
}
