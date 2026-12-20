package server.cli;

import model.AccountType;
import model.persistence.InMemoryAccountRepository;
import model.persistence.InMemorySecurityLogRepository;
import model.security.LockoutPolicy;
import model.security.PasswordHasher;
import model.service.AuthService;
import model.service.SecurityLog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@ExtendWith(OutputCaptureExtension.class)
class CreateAdminCommandTest {

    private final InMemoryAccountRepository accounts = new InMemoryAccountRepository();
    private final AuthService auth = new AuthService(accounts, new PasswordHasher(1000),
            new SecurityLog(new InMemorySecurityLogRepository(), Clock.systemUTC()), LockoutPolicy.DEFAULT);
    private final CreateAdminCommand command = new CreateAdminCommand(auth);

    private static PasswordSource stdin(String text) {
        return PasswordSource.firstLine(new StringReader(text));
    }

    @Test
    void createsTheFirstAdministratorOnceThenRefuses(CapturedOutput output) {
        assertEquals(CreateAdminCommand.EXIT_CREATED,
                command.run(List.of("--id", "root", "--email", "root@example.org"), stdin("TopSecret1\n")));
        assertTrue(accounts.existsByType(AccountType.Admin));
        assertTrue(auth.login("root", "TopSecret1".toCharArray()).isPresent());

        assertEquals(CreateAdminCommand.EXIT_REFUSED,
                command.run(List.of("--id=other", "--email=o@example.org"), stdin("Another22\n")));
        assertFalse(accounts.existsById("other"));
        assertTrue(output.getAll().contains(AuthService.MSG_ADMIN_EXISTS));
        assertFalse(output.getAll().contains("TopSecret1"));
        assertFalse(output.getAll().contains("Another22"));
    }

    @Test
    void invalidInputIsRefusedWithoutStoringAnything() {
        assertEquals(CreateAdminCommand.EXIT_USAGE, command.run(List.of("--id", "root"), stdin("TopSecret1\n")));
        assertEquals(CreateAdminCommand.EXIT_USAGE, command.run(List.of("--bogus", "x"), stdin("TopSecret1\n")));
        assertEquals(CreateAdminCommand.EXIT_USAGE, command.run(List.of("--id"), stdin("TopSecret1\n")));
        assertEquals(CreateAdminCommand.EXIT_REFUSED,
                command.run(List.of("--id", "root", "--email", "root@example.org"), stdin("short\n")));
        assertEquals(CreateAdminCommand.EXIT_REFUSED,
                command.run(List.of("--id", "root", "--email", "not-an-email"), stdin("TopSecret1\n")));
        assertEquals(CreateAdminCommand.EXIT_REFUSED,
                command.run(List.of("--id", "ro\u3164ot", "--email", "root@example.org"), stdin("TopSecret1\n")));
        assertFalse(accounts.existsByType(AccountType.Admin));
    }

    @Test
    void passwordSources(@TempDir Path dir) throws IOException {
        assertArrayEquals("abc".toCharArray(), stdin("abc\r\nrest").read("root"));
        assertArrayEquals(new char[0], stdin("").read("root"));
        assertThrows(IOException.class, () -> stdin("x".repeat(PasswordSource.MAX_LENGTH + 1)).read("root"));

        Path file = dir.resolve("password");
        Files.writeString(file, "Pässword9\n", StandardCharsets.UTF_8);
        assertArrayEquals("Pässword9".toCharArray(), PasswordSource.file(file).read("root"));
        Files.write(file, new byte[]{(byte) 0xff, (byte) 0xfe});
        assertThrows(IOException.class, () -> PasswordSource.file(file).read("root"));
    }
}
