package server.cli;

import java.io.Console;
import java.io.IOException;
import java.io.Reader;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * Where {@code create-admin} reads the password from. Passwords are read as {@code char[]},
 * never echoed and never logged.
 */
@FunctionalInterface
public interface PasswordSource {

    /** Longest accepted password, in characters. */
    int MAX_LENGTH = 1024;

    /**
     * @param id the administrator's id, for a prompt
     * @return the password; the caller clears it after use
     * @throws IOException if it cannot be read, or the two entries on a terminal differ
     */
    char[] read(String id) throws IOException;

    /**
     * The first line of a stream (e.g. stdin when piped), without the line break.
     */
    static PasswordSource firstLine(Reader in) {
        return id -> {
            // One more than the limit, for a "\r" before the line break.
            char[] buffer = new char[MAX_LENGTH + 1];
            int length = 0;
            int c;
            while ((c = in.read()) >= 0 && c != '\n') {
                if (length == buffer.length || (length == MAX_LENGTH && c != '\r')) {
                    Arrays.fill(buffer, '\0');
                    throw new IOException("The password is longer than " + MAX_LENGTH + " characters");
                }
                buffer[length++] = (char) c;
            }
            if (length > 0 && buffer[length - 1] == '\r') {
                length--;
            }
            char[] password = Arrays.copyOf(buffer, length);
            Arrays.fill(buffer, '\0');
            return password;
        };
    }

    /**
     * A file holding the password (UTF-8; one trailing line break is ignored), e.g. a
     * container secret named by {@code CWC_ADMIN_PASSWORD_FILE}.
     */
    static PasswordSource file(Path path) {
        return id -> {
            byte[] bytes = Files.readAllBytes(path);
            try {
                CharBuffer chars = StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(bytes));
                int length = chars.remaining();
                if (length > 0 && chars.get(length - 1) == '\n') {
                    length--;
                }
                if (length > 0 && chars.get(length - 1) == '\r') {
                    length--;
                }
                char[] password = new char[length];
                chars.get(password, 0, length);
                Arrays.fill(chars.array(), '\0');
                return password;
            } catch (CharacterCodingException e) {
                throw new IOException("The password file is not valid UTF-8");
            } finally {
                Arrays.fill(bytes, (byte) 0);
            }
        };
    }

    /**
     * Asks twice on the terminal without echo.
     */
    static PasswordSource console(Console console) {
        return id -> {
            char[] first = console.readPassword("Password for %s: ", id);
            char[] second = console.readPassword("Repeat the password: ");
            try {
                if (first == null || second == null) {
                    throw new IOException("No password was entered");
                }
                if (!Arrays.equals(first, second)) {
                    throw new IOException("The two passwords differ");
                }
                return first.clone();
            } finally {
                if (first != null) {
                    Arrays.fill(first, '\0');
                }
                if (second != null) {
                    Arrays.fill(second, '\0');
                }
            }
        };
    }
}
