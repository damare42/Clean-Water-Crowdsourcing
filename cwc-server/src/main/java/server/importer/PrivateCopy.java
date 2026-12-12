package server.importer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Set;

/**
 * A private copy of the file to import, made once and hashed while copying, so that the
 * SHA-256 recorded for the import is exactly that of the bytes imported: the original may
 * change meanwhile (e.g. the desktop app writes to it) without affecting either.
 * <p>
 * Before anything is read, the original must be a regular file (not a link, folder, device or
 * pipe, so nothing can stall the command), no larger than the limit, and without an
 * unfinished transaction next to it ({@code -journal} or {@code -wal}). The copy lives in a new
 * directory in the system's temporary directory, readable only by the owner, and
 * {@link #close()} deletes both (also after a failure).
 */
public final class PrivateCopy implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(PrivateCopy.class);

    /** The largest file imported: far more than any desktop database. */
    public static final long MAX_BYTES = 1L << 30;

    private final Path directory;
    private final Path file;
    private final String sha256;

    private PrivateCopy(Path directory, Path file, String sha256) {
        this.directory = directory;
        this.file = file;
        this.sha256 = sha256;
    }

    /**
     * Checks the original and copies it.
     *
     * @param source   the file to import
     * @param maxBytes the largest file accepted
     * @throws DesktopFileException if the original is refused or cannot be copied
     */
    public static PrivateCopy of(Path source, long maxBytes) {
        String name = String.valueOf(source.getFileName());
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(source, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException e) {
            throw new DesktopFileException("Not a file: " + name);
        } catch (IOException e) {
            throw new DesktopFileException("Cannot read the file: " + e.getMessage(), e);
        }
        if (!attributes.isRegularFile()) {
            throw new DesktopFileException("Not a regular file (a link, folder, device or pipe): " + name
                    + "; give the path of the database file itself");
        }
        if (attributes.size() > maxBytes) {
            throw new DesktopFileException("The file is larger than " + maxBytes / (1024 * 1024) + " MB, far more "
                    + "than a desktop database");
        }
        DesktopDatabase.checkNoUnfinishedTransaction(source);
        Path directory = createPrivateDirectory();
        try {
            Path copy = directory.resolve("desktop.db");
            createPrivateFile(copy);
            String sha256 = copyAndHash(source, copy, maxBytes);
            return new PrivateCopy(directory, copy, sha256);
        } catch (RuntimeException e) {
            delete(directory);
            throw e;
        }
    }

    /**
     * @return the copy, to open
     */
    public Path file() {
        return file;
    }

    /**
     * @return the SHA-256 of the copied bytes, lower-case hex
     */
    public String sha256() {
        return sha256;
    }

    /** Deletes the copy and its directory. */
    @Override
    public void close() {
        delete(directory);
    }

    private static boolean posix() {
        return FileSystems.getDefault().supportedFileAttributeViews().contains("posix");
    }

    private static Path createPrivateDirectory() {
        try {
            return posix()
                    ? Files.createTempDirectory("cwc-import-",
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
                    : Files.createTempDirectory("cwc-import-");
        } catch (IOException e) {
            throw new DesktopFileException("Cannot create a temporary directory for the copy: " + e.getMessage(), e);
        }
    }

    private static void createPrivateFile(Path file) {
        try {
            if (posix()) {
                Files.createFile(file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            } else {
                Files.createFile(file);
            }
        } catch (IOException e) {
            throw new DesktopFileException("Cannot create the copy: " + e.getMessage(), e);
        }
    }

    static String copyAndHash(Path source, Path target, long maxBytes) {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
        try (SeekableByteChannel in = Files.newByteChannel(source,
                Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS));
             SeekableByteChannel out = Files.newByteChannel(target, StandardOpenOption.WRITE)) {
            ByteBuffer buffer = ByteBuffer.allocate(64 * 1024);
            long total = 0;
            while (in.read(buffer) > 0) {
                buffer.flip();
                total += buffer.remaining();
                if (total > maxBytes) {
                    throw new DesktopFileException("The file grew beyond " + maxBytes / (1024 * 1024)
                            + " MB while it was copied");
                }
                digest.update(buffer.duplicate());
                while (buffer.hasRemaining()) {
                    out.write(buffer);
                }
                buffer.clear();
            }
        } catch (IOException e) {
            throw new DesktopFileException("Cannot copy the file: " + e.getMessage(), e);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static void delete(Path directory) {
        try (var entries = Files.list(directory)) {
            for (Path entry : entries.toList()) {
                Files.deleteIfExists(entry);
            }
        } catch (IOException e) {
            // best effort below
        }
        try {
            Files.deleteIfExists(directory);
        } catch (IOException e) {
            // Only in the owner's temporary directory, readable only by the owner.
            LOGGER.warn("Could not delete the temporary copy {}: {}", directory, e.getMessage());
        }
    }
}
