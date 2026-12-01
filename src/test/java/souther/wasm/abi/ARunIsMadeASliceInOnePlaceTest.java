package souther.wasm.abi;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * A slice is made of an address and a length in {@code runtime/src/run.rs} and nowhere else.
 *
 * <p>An address and a length that lie in memory are a run WebAssembly reads, and may still be no
 * slice Rust may hold: Rust's does not start at address 0, even when it is empty, nor run past what
 * an {@code isize} counts. A reader that made its own slice asked whatever it remembered to, and the
 * JSON reader once asked only whether the run lay in memory, which address 0 does. {@code run.rs}
 * asks what Rust asks, once, and says whether the run is a caller's, refused where it is no slice,
 * or this runtime's own, which ends the call as this runtime broken where it is not. This holds
 * every other source file of the runtime, in whatever directory, to going through it.
 */
class ARunIsMadeASliceInOnePlaceTest {

    private static final Path SOURCE = Path.of("runtime", "src");

    /** What makes a slice, or text, of an address and a length. */
    private static final Pattern MAKES_A_SLICE = Pattern.compile("from_raw_parts|from_utf8_unchecked");

    @Test
    void noFileButRunMakesASliceOfAnAddress() throws IOException {
        List<String> made = new ArrayList<>();
        try (Stream<Path> files = Files.walk(SOURCE)) {
            for (Path each : files.filter(file -> file.toString().endsWith(".rs")).sorted().toList()) {
                if (each.equals(SOURCE.resolve("run.rs"))) {
                    continue;
                }
                List<String> lines = Files.readAllLines(each, StandardCharsets.UTF_8);
                for (int i = 0; i < lines.size(); i++) {
                    String line = lines.get(i).strip();
                    if (!line.startsWith("//") && MAKES_A_SLICE.matcher(line).find()) {
                        made.add(SOURCE.relativize(each) + ":" + (i + 1) + " " + line);
                    }
                }
            }
        }
        assertThat(made).describedAs("slices made of an address outside run.rs").isEmpty();
    }

    @Test
    void runMakesThem() throws IOException {
        String run = Files.readString(SOURCE.resolve("run.rs"), StandardCharsets.UTF_8);

        assertThat(MAKES_A_SLICE.matcher(run).find())
                .describedAs("run.rs is where slices are made, so the pattern finds them there")
                .isTrue();
    }
}
