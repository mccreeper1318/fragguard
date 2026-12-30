package org.pinnaclesmp.fragguard;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;

/** Java 25 Win32 binding. Loaded only on Windows, with no bundled native binaries. */
final class WindowsMaintenanceFiles {
    private static final int DRIVE_FIXED = 3;
    private static final int MOVEFILE_REPLACE_EXISTING = 1;
    private static final int MOVEFILE_WRITE_THROUGH = 8;

    private WindowsMaintenanceFiles() { }

    static void check(Path directory) throws IOException {
        execute(directory, null, null, false);
    }

    static void move(Path source, Path target, boolean replace) throws IOException {
        execute(source.getParent(), source, target, replace);
    }

    private static void execute(Path directory, Path source, Path target, boolean replace)
            throws IOException {
        try (Arena arena = Arena.ofConfined()) {
            Linker linker = Linker.nativeLinker();
            SymbolLookup kernel = SymbolLookup.libraryLookup("kernel32.dll", arena);
            MethodHandle driveType = linker.downcallHandle(kernel.find("GetDriveTypeW").orElseThrow(),
                    FunctionDescriptor.of(JAVA_INT, ADDRESS));
            MethodHandle move = linker.downcallHandle(kernel.find("MoveFileExW").orElseThrow(),
                    FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT),
                    Linker.Option.captureCallState("GetLastError"));
            Path parent = localNtfs(directory, driveType, arena);
            if (source == null) return; // Preflight resolves both APIs before writing metadata.
            Path destination = directory.equals(target.getParent()) ? parent
                    : localNtfs(target.getParent(), driveType, arena);
            if (!parent.getRoot().equals(destination.getRoot())) {
                throw new IOException("Cross-drive maintenance moves are unsupported");
            }

            // No COPY_ALLOWED. A different volume (including a nested mount)
            // must fail instead of silently degrading to copy/delete.
            int flags = MOVEFILE_WRITE_THROUGH | (replace ? MOVEFILE_REPLACE_EXISTING : 0);
            MemorySegment from = wide(arena, "\\\\?\\" + parent.resolve(source.getFileName()));
            MemorySegment to = wide(arena, "\\\\?\\" + destination.resolve(target.getFileName()));
            var layout = Linker.Option.captureStateLayout();
            long offset = layout.byteOffset(MemoryLayout.PathElement.groupElement("GetLastError"));
            MemorySegment state = arena.allocate(layout);
            if ((int) move.invokeExact(state, from, to, flags) == 0) {
                throw new IOException("MoveFileExW write-through failed (Win32 error "
                        + state.get(JAVA_INT, offset) + ") moving " + source + " to " + target);
            }
        } catch (IOException failure) {
            throw failure;
        } catch (Throwable failure) {
            if (failure instanceof VirtualMachineError fatal) throw fatal;
            throw new IOException("Windows write-through unavailable. Check Java 25 native access "
                    + "(--enable-native-access=ALL-UNNAMED) and local NTFS storage", failure);
        }
    }

    private static Path localNtfs(Path directory, MethodHandle driveType, Arena arena)
            throws Throwable {
        if (directory.getFileSystem() != FileSystems.getDefault()) {
            throw new IOException("Unsupported Windows filesystem provider");
        }
        Path real = directory.toRealPath();
        String root = real.getRoot().toString();
        if (root.startsWith("\\\\") || (int) driveType.invokeExact(wide(arena, root)) != DRIVE_FIXED
                || !"NTFS".equalsIgnoreCase(Files.getFileStore(real).type())) {
            throw new IOException("Windows maintenance requires a local fixed NTFS volume");
        }
        return real;
    }

    private static MemorySegment wide(Arena arena, String value) {
        return arena.allocateFrom(value, StandardCharsets.UTF_16LE);
    }
}
