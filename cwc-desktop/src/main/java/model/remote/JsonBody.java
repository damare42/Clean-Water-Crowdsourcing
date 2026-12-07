package model.remote;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Builds a flat JSON object for a request body. Values are text (String or {@code char[]},
 * e.g. a password, which never becomes a String), numbers, enums (by name) or null. The
 * buffers that held a password are cleared by {@link #toBytes()}.
 */
final class JsonBody {

    private char[] chars = new char[256];
    private int length;
    private boolean first = true;

    JsonBody() {
        append('{');
    }

    JsonBody text(String name, String value) {
        key(name);
        if (value == null) {
            appendRaw("null");
        } else {
            quoted(value.toCharArray());
        }
        return this;
    }

    JsonBody secret(String name, char[] value) {
        key(name);
        if (value == null) {
            appendRaw("null");
        } else {
            quoted(value);
        }
        return this;
    }

    JsonBody number(String name, double value) {
        key(name);
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("Not a number: " + name);
        }
        appendRaw(java.math.BigDecimal.valueOf(value).toPlainString());
        return this;
    }

    JsonBody name(String name, Enum<?> value) {
        return text(name, value == null ? null : value.name());
    }

    /**
     * @return the UTF-8 bytes of the object; this builder's buffer is cleared
     */
    byte[] toBytes() {
        append('}');
        try {
            ByteBuffer encoded = StandardCharsets.UTF_8.newEncoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .encode(CharBuffer.wrap(chars, 0, length));
            byte[] bytes = new byte[encoded.remaining()];
            encoded.get(bytes);
            if (encoded.hasArray()) {
                Arrays.fill(encoded.array(), (byte) 0);
            }
            return bytes;
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("The text cannot be sent (invalid characters)", e);
        } finally {
            Arrays.fill(chars, '\0');
            length = 0;
        }
    }

    private void key(String name) {
        if (!first) {
            append(',');
        }
        first = false;
        quoted(name.toCharArray());
        append(':');
    }

    private void quoted(char[] value) {
        append('"');
        for (char c : value) {
            switch (c) {
                case '"' -> appendRaw("\\\"");
                case '\\' -> appendRaw("\\\\");
                case '\n' -> appendRaw("\\n");
                case '\r' -> appendRaw("\\r");
                case '\t' -> appendRaw("\\t");
                default -> {
                    if (c < 0x20 || c == ' ' || c == ' ') {
                        appendRaw(String.format("\\u%04x", (int) c));
                    } else {
                        append(c);
                    }
                }
            }
        }
        append('"');
    }

    private void appendRaw(String text) {
        for (int i = 0; i < text.length(); i++) {
            append(text.charAt(i));
        }
    }

    private void append(char c) {
        if (length == chars.length) {
            char[] bigger = Arrays.copyOf(chars, chars.length * 2);
            Arrays.fill(chars, '\0');
            chars = bigger;
        }
        chars[length++] = c;
    }
}
