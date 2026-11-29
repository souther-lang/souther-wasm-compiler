package souther.wasm.abi;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Every number and every word the runtime lays out what crosses by, held against a file named for
 * {@link RuntimeAbi#VERSION}: where each field of the failure record lies, the tag and the words of
 * every cell, a descriptor's kinds and the words of its layout, the words a typed call is laid out
 * by, a lifted result's words, and the text an answer and a refused call are written in.
 *
 * <p>{@code surface-v<N>.txt} holds what the module is called by; this holds what what it is called
 * with and what it answers are laid out as, which a body the compiler emits, the glue and a JVM host
 * read as surely as they call an export. Read off the runtime's source rather than from a list
 * written here, so a word moved anywhere in it fails this until the version is raised. Raising it
 * needs a new {@code layout-v<N>.txt}; the file of a version that has shipped is not edited.
 *
 * <p>Left out is only what no caller sees: the version itself, the reasons (which the surface
 * holds), the size of a page and the arena's alignment, how a tree balances, how much room a
 * buffer starts with, and the list of issues a call keeps until it writes them.
 */
class TheLayoutsThatCrossChangeOnlyWithTheAbiVersionTest {

    private static final Path SOURCE = Path.of("runtime", "src");

    private static final Pattern DECLARED = Pattern.compile(
            "^\\s*(?:pub(?:\\(crate\\))? )?const ([A-Z][A-Z0-9_]*): ([^=]+?) = (.+);\\s*$");

    /** What a caller never sees, by the file it is declared in. */
    private static final Map<String, Pattern> UNSEEN = Map.of(
            "lib.rs", Pattern.compile("ABI_VERSION|REASON_.*|PAGE|ALIGN"),
            "tree.rs", Pattern.compile(".*"),
            "text.rs", Pattern.compile("INITIAL_ROOM|EMPTY"),
            "value.rs", Pattern.compile("INITIAL_ROOM"),
            "issues.rs", Pattern.compile("OFF_.*|RECORD"));

    @Test
    void laysOutWhatTheFileOfItsVersionSays() throws IOException {
        String file = "layout-v" + RuntimeAbi.VERSION + ".txt";
        try (InputStream in = getClass().getResourceAsStream(file)) {
            assertThat(in).describedAs(file + " for RuntimeAbi.VERSION").isNotNull();

            assertThat(layout()).isEqualTo(
                    new String(in.readAllBytes(), StandardCharsets.UTF_8).stripTrailing());
        }
    }

    @Test
    void aJvmHostReadsTheFailureRecordWhereTheRuntimeWritesIt() {
        List<String> layout = layout().lines().toList();

        assertThat(layout).contains(
                "lib.rs FAILURE_BYTES usize = " + RuntimeAbi.FAILURE_BYTES,
                "lib.rs OFF_GENERATION usize = " + RuntimeAbi.FAILURE_OFF_GENERATION,
                "lib.rs OFF_REASON usize = " + RuntimeAbi.FAILURE_OFF_REASON,
                "lib.rs OFF_DESCRIPTOR usize = " + RuntimeAbi.FAILURE_OFF_DESCRIPTOR,
                "lib.rs OFF_AUX0 usize = " + RuntimeAbi.FAILURE_OFF_AUX0,
                "lib.rs OFF_AUX1 usize = " + RuntimeAbi.FAILURE_OFF_AUX1);
    }

    /** Each constant that crosses, one to a line, by its file, its name, its type and its value. */
    private static String layout() {
        List<String> lines = new ArrayList<>();
        try (Stream<Path> files = Files.list(SOURCE)) {
            for (Path each : files.sorted().toList()) {
                String name = each.getFileName().toString();
                Pattern unseen = UNSEEN.getOrDefault(name, Pattern.compile("$^"));
                for (String line : Files.readAllLines(each, StandardCharsets.UTF_8)) {
                    Matcher declared = DECLARED.matcher(line);
                    if (declared.matches() && !unseen.matcher(declared.group(1)).matches()) {
                        lines.add(name + " " + declared.group(1) + " " + declared.group(2).strip()
                                + " = " + valueOf(declared.group(3).strip()));
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return String.join("\n", lines);
    }

    /**
     * A constant's value: the number an arithmetic of literals comes to, so that writing one number
     * another way is not a change, and any other value as it is written.
     */
    private static String valueOf(String written) {
        if (!written.matches("[-(0-9][-+*()<\\s0-9a-fA-Fx_]*")) {
            return written;
        }
        return Long.toString(new Arithmetic(written.replace("_", "")).whole());
    }

    /** Integer literals joined by {@code +}, {@code -}, {@code *} and {@code <<}, in parentheses. */
    private static final class Arithmetic {

        private final String text;
        private int at;

        Arithmetic(String text) {
            this.text = text;
        }

        long whole() {
            long value = shift();
            spaces();
            if (at != text.length()) {
                throw new IllegalArgumentException("not arithmetic: " + text);
            }
            return value;
        }

        private long shift() {
            long value = sum();
            while (next("<<")) {
                value <<= sum();
            }
            return value;
        }

        private long sum() {
            long value = product();
            while (true) {
                if (next("+")) {
                    value += product();
                } else if (next("-")) {
                    value -= product();
                } else {
                    return value;
                }
            }
        }

        private long product() {
            long value = unary();
            while (next("*")) {
                value *= unary();
            }
            return value;
        }

        private long unary() {
            if (next("-")) {
                return -unary();
            }
            if (next("(")) {
                long value = shift();
                if (!next(")")) {
                    throw new IllegalArgumentException("not arithmetic: " + text);
                }
                return value;
            }
            spaces();
            int from = at;
            if (text.startsWith("0x", at)) {
                at += 2;
                while (at < text.length() && Character.digit(text.charAt(at), 16) >= 0) {
                    at++;
                }
                return Long.parseLong(text.substring(from + 2, at), 16);
            }
            while (at < text.length() && Character.isDigit(text.charAt(at))) {
                at++;
            }
            return Long.parseLong(text.substring(from, at));
        }

        private boolean next(String token) {
            spaces();
            if (text.startsWith(token, at)) {
                at += token.length();
                return true;
            }
            return false;
        }

        private void spaces() {
            while (at < text.length() && text.charAt(at) == ' ') {
                at++;
            }
        }
    }
}
