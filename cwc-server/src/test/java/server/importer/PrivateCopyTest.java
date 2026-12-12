package server.importer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The private copy is deleted however the command ends (close, failure, or the JVM stopping on
 * a signal), a file swapped between the check and the open is refused, and copies left by a
 * killed import are swept without touching anything that is not one.
 */
class PrivateCopyTest {

    @TempDir
    Path dir;

    private Path original() throws IOException {
        return Files.writeString(dir.resolve("cwc.db"), "desktop bytes ".repeat(100));
    }

    @Test
    void theShutdownHookDeletesTheCopy() throws IOException {
        PrivateCopy copy = PrivateCopy.of(original(), PrivateCopy.MAX_BYTES);
        Path folder = copy.file().getParent();
        assertTrue(Files.exists(copy.file()));
        Thread hook = copy.shutdownHook();
        hook.run(); // what the JVM does on TERM, INT or HUP
        assertFalse(Files.exists(folder), "the hook deleted the copy and its folder");
        copy.close(); // still fine afterwards
        assertFalse(Runtime.getRuntime().removeShutdownHook(hook), "close() removed the hook");
    }

    @Test
    void closeDeletesTheCopyAndRemovesTheHook() throws IOException {
        PrivateCopy copy = PrivateCopy.of(original(), PrivateCopy.MAX_BYTES);
        Path folder = copy.file().getParent();
        copy.close();
        assertFalse(Files.exists(folder));
        assertFalse(Runtime.getRuntime().removeShutdownHook(copy.shutdownHook()), "no hook left registered");
        copy.close();
    }

    @Test
    void closeAndTheHookMayRace() throws Exception {
        for (int i = 0; i < 20; i++) {
            PrivateCopy copy = PrivateCopy.of(original(), PrivateCopy.MAX_BYTES);
            Path folder = copy.file().getParent();
            CountDownLatch start = new CountDownLatch(1);
            Thread hook = new Thread(() -> {
                await(start);
                copy.shutdownHook().run();
            });
            hook.start();
            start.countDown();
            copy.close();
            hook.join(10_000);
            assertFalse(Files.exists(folder));
        }
    }

    @Test
    void refusesAFileSwappedBeforeItIsOpened() throws IOException {
        Path original = original();
        Path other = Files.writeString(dir.resolve("other.db"), "other");
        Object originalKey = key(original);
        assumeTrue(originalKey != null, "this file system has file keys");
        Path target = Files.createFile(dir.resolve("copy.db"));
        DesktopFileException swapped = assertThrows(DesktopFileException.class,
                () -> PrivateCopy.copyAndHash(original, target, PrivateCopy.MAX_BYTES, key(other)));
        assertTrue(swapped.getMessage().startsWith("The file was replaced while it was opened: cwc.db"),
                swapped.getMessage());
        assertEquals(64, PrivateCopy.copyAndHash(original, target, PrivateCopy.MAX_BYTES, originalKey).length());
    }

    @Test
    void sweepsOnlyThisUsersOldPrivateCopies() throws IOException {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
        Instant now = Instant.now();
        Path old = privateFolder("cwc-import-old", now.minus(Duration.ofDays(2)));
        Path outside = Files.writeString(dir.resolve("outside.txt"), "keep");
        Files.createSymbolicLink(old.resolve("link"), outside);
        setTime(old, now.minus(Duration.ofDays(2)));
        Path recent = privateFolder("cwc-import-recent", now.minus(Duration.ofHours(1)));
        Path open = privateFolder("cwc-import-open", now.minus(Duration.ofDays(2)));
        Files.setPosixFilePermissions(open, PosixFilePermissions.fromString("rwxr-xr-x"));
        Path otherName = privateFolder("other-old", now.minus(Duration.ofDays(2)));
        Path victim = privateFolder("victim", now.minus(Duration.ofDays(2)));
        Path link = Files.createSymbolicLink(dir.resolve("cwc-import-link"), victim);
        Path notFolder = Files.writeString(dir.resolve("cwc-import-file"), "x");
        setTime(notFolder, now.minus(Duration.ofDays(2)));

        assertEquals(1, PrivateCopy.removeStale(dir, now.minus(Duration.ofDays(1))));

        assertFalse(Files.exists(old, LinkOption.NOFOLLOW_LINKS), "the old private copy is removed");
        assertEquals("keep", Files.readString(outside), "a link inside is not followed");
        for (Path kept : new Path[]{recent, open, otherName, victim, notFolder}) {
            assertTrue(Files.exists(kept, LinkOption.NOFOLLOW_LINKS), kept + " is kept");
        }
        assertTrue(Files.isSymbolicLink(link), "a link named like a copy is kept");
        assertTrue(Files.exists(victim.resolve("desktop.db")), "and what it points to");
        try (var left = Files.list(dir)) {
            assertTrue(left.noneMatch(p -> p.getFileName().toString().startsWith("cwc-import-owner-")),
                    "no probe file left");
        }
    }

    @Test
    void leavesOtherUsersFoldersAlone() throws IOException {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
        Instant now = Instant.now();
        Path theirs = privateFolder("cwc-import-theirs", now.minus(Duration.ofDays(2)));
        UserPrincipal nobody;
        try {
            nobody = dir.getFileSystem().getUserPrincipalLookupService().lookupPrincipalByName("nobody");
            Files.setOwner(theirs, nobody);
        } catch (IOException | UnsupportedOperationException e) {
            assumeTrue(false, "cannot give a folder to another user here");
            return;
        }
        setTime(theirs, now.minus(Duration.ofDays(2)));
        assumeTrue(!Files.getOwner(theirs).equals(Files.getOwner(dir)), "running as nobody");
        assertEquals(0, PrivateCopy.removeStale(dir, now.minus(Duration.ofDays(1))));
        assertTrue(Files.exists(theirs.resolve("desktop.db")));
    }

    private Path privateFolder(String name, Instant modified) throws IOException {
        Path folder = Files.createDirectory(dir.resolve(name),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        Files.writeString(folder.resolve("desktop.db"), "copy");
        setTime(folder, modified);
        return folder;
    }

    private static void setTime(Path path, Instant time) throws IOException {
        Files.setLastModifiedTime(path, FileTime.from(time));
    }

    private static Object key(Path path) throws IOException {
        return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).fileKey();
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
