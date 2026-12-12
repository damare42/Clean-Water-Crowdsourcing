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
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;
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
 * {@link #close()} deletes both (also after a failure). A shutdown hook deletes them too if the
 * JVM is stopped by a signal (TERM, INT, HUP) meanwhile; only a KILL (or a power cut) can leave a
 * copy behind, which {@link #removeStale} deletes at the next import once it is a day old.
 */
public final class PrivateCopy implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(PrivateCopy.class);

    /** The largest file imported: far more than any desktop database. */
    public static final long MAX_BYTES = 1L << 30;
    /** The name prefix of the private directories in the temporary directory. */
    static final String PREFIX = "cwc-import-";
    private static final Set<PosixFilePermission> OWNER_ONLY = PosixFilePermissions.fromString("rwx------");

    private final Path file;
    private final String sha256;
    private final Deletion deletion;

    private PrivateCopy(Path file, String sha256, Deletion deletion) {
        this.file = file;
        this.sha256 = sha256;
        this.deletion = deletion;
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
        Deletion deletion = new Deletion(createPrivateDirectory());
        try {
            Path copy = deletion.directory.resolve("desktop.db");
            createPrivateFile(copy);
            String sha256 = copyAndHash(source, copy, maxBytes, attributes.fileKey());
            return new PrivateCopy(copy, sha256, deletion);
        } catch (RuntimeException e) {
            deletion.close();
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

    /** Deletes the copy and its directory (once; later calls do nothing). */
    @Override
    public void close() {
        deletion.close();
    }

    /** The shutdown hook that deletes the copy if the JVM stops first; for tests. */
    Thread shutdownHook() {
        return deletion.hook;
    }

    /**
     * Deletes the directory once, from {@link #close()} or from the shutdown hook, whichever comes
     * first; the other waits for it (synchronized), so the JVM does not exit half-way.
     */
    private static final class Deletion implements Runnable {

        private final Path directory;
        private final Thread hook;
        private boolean done;

        Deletion(Path directory) {
            this.directory = directory;
            this.hook = new Thread(this, "cwc-import-copy-cleanup");
            try {
                Runtime.getRuntime().addShutdownHook(hook);
            } catch (IllegalStateException e) {
                // Already shutting down: nothing will be imported anyway.
                delete(directory);
                throw new DesktopFileException("The server is shutting down", e);
            }
        }

        @Override
        public synchronized void run() {
            if (!done) {
                done = true;
                delete(directory);
            }
        }

        void close() {
            run();
            if (Thread.currentThread() != hook) {
                try {
                    Runtime.getRuntime().removeShutdownHook(hook);
                } catch (IllegalStateException e) {
                    // Shutting down: the hook runs and finds the copy deleted.
                }
            }
        }
    }

    /**
     * Deletes private copies left behind by an import that was killed: only directories in the
     * temporary directory named {@code cwc-import-*} that are not links, belong to this user, are
     * readable only by them and were last changed before the cutoff. Their entries are deleted
     * without following links (a link inside is deleted itself), then the directory. Does nothing
     * where there are no POSIX owners and permissions.
     *
     * @return how many directories were removed
     */
    public static int removeStale(Instant cutoff) {
        return removeStale(Path.of(System.getProperty("java.io.tmpdir")), cutoff);
    }

    static int removeStale(Path temp, Instant cutoff) {
        if (!posix()) {
            return 0;
        }
        int removed = 0;
        try (var entries = Files.newDirectoryStream(temp, PREFIX + "*")) {
            UserPrincipal me = null;
            for (Path entry : entries) {
                PosixFileAttributes attributes;
                try {
                    attributes = Files.readAttributes(entry, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                } catch (IOException e) {
                    continue; // gone meanwhile, or not ours to read
                }
                if (me == null) {
                    me = currentUser(temp);
                }
                if (attributes.isDirectory() && attributes.owner().equals(me)
                        && attributes.permissions().equals(OWNER_ONLY)
                        && attributes.lastModifiedTime().toInstant().isBefore(cutoff)) {
                    delete(entry);
                    if (Files.notExists(entry, LinkOption.NOFOLLOW_LINKS)) {
                        removed++;
                    }
                }
            }
        } catch (IOException e) {
            LOGGER.warn("Could not look for old temporary copies in {}: {}", temp, e.getMessage());
        }
        if (removed > 0) {
            LOGGER.info("Removed {} temporary cop{} left behind by an earlier import that was stopped", removed,
                    removed == 1 ? "y" : "ies");
        }
        return removed;
    }

    /** This process's user: the owner of a file it creates. */
    private static UserPrincipal currentUser(Path temp) throws IOException {
        Path probe = Files.createTempFile(temp, PREFIX + "owner-", ".tmp");
        try {
            return Files.getOwner(probe, LinkOption.NOFOLLOW_LINKS);
        } finally {
            Files.deleteIfExists(probe);
        }
    }

    private static boolean posix() {
        return FileSystems.getDefault().supportedFileAttributeViews().contains("posix");
    }

    private static Path createPrivateDirectory() {
        try {
            return posix()
                    ? Files.createTempDirectory(PREFIX, PosixFilePermissions.asFileAttribute(OWNER_ONLY))
                    : Files.createTempDirectory(PREFIX);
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

    /**
     * Copies and hashes the original, opened without following links. Right after opening, the
     * path's attributes are read again: it must still be a regular file with the file key (device
     * and inode) checked before, else it was swapped meanwhile and is refused. What cannot be
     * closed in pure Java is the moment between that check and the open itself: a pipe swapped in
     * exactly then makes the open wait for a writer (Java cannot open with O_NONBLOCK). That takes
     * write access to the file's folder at the right instant, and the command can be stopped.
     *
     * @param expectedKey the file key from the first check (null where the platform has none)
     */
    static String copyAndHash(Path source, Path target, long maxBytes, Object expectedKey) {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
        try (SeekableByteChannel in = Files.newByteChannel(source,
                Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS));
             SeekableByteChannel out = Files.newByteChannel(target, StandardOpenOption.WRITE)) {
            BasicFileAttributes opened = Files.readAttributes(source, BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
            if (!opened.isRegularFile() || !Objects.equals(expectedKey, opened.fileKey())) {
                throw new DesktopFileException("The file was replaced while it was opened: "
                        + source.getFileName() + "; try again");
            }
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
