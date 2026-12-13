package io.gommage.sandbox;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Comparator;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Folders and files on the host that are mounted into sandbox containers.
 *
 * <p>The permissions are set by hand because the container's user is not the user of this
 * process and must still be able to read what is written here, whatever the umask of this
 * process is.
 */
final class HostFiles {

    private static final Logger log = LoggerFactory.getLogger(HostFiles.class);

    private HostFiles() {
    }

    static void createReadableDir(Path dir) throws IOException {
        Files.createDirectories(dir);
        Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwxr-xr-x"));
    }

    static void writeReadableFile(Path file, String content) throws IOException {
        Files.writeString(file, content, StandardCharsets.UTF_8);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r--r--"));
    }

    /**
     * Copies the stream into the file, readable by the container's user.
     *
     * @return how many bytes were written
     * @throws FileTooLargeException if the stream holds more than maxBytes. The file is deleted.
     */
    static long writeReadableFile(Path file, InputStream content, long maxBytes)
            throws IOException, FileTooLargeException {
        long written = 0;
        try (OutputStream out = Files.newOutputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = content.read(buffer)) != -1) {
                written += read;
                if (written > maxBytes) {
                    break;
                }
                out.write(buffer, 0, read);
            }
        }
        if (written > maxBytes) {
            deleteFile(file);
            throw new FileTooLargeException("The file is larger than " + maxBytes + " bytes, the most one upload may be");
        }
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r--r--"));
        return written;
    }

    /** Deletes the folder and everything in it. Logs instead of failing, so cleanup always goes on. */
    static void deleteTree(Path dir) {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(dir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.delete(path);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        } catch (IOException | UncheckedIOException e) {
            log.warn("Could not delete folder {}", dir, e);
        }
    }

    /** Deletes one file. Logs instead of failing. */
    static void deleteFile(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            log.warn("Could not delete file {}", file, e);
        }
    }
}
