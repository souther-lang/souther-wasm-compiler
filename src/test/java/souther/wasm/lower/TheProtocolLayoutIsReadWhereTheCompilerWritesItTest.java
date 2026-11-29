package souther.wasm.lower;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import souther.wasm.link.CanonicalAbi;
import souther.wasm.link.TypedOffering;

/**
 * The words of a typed program's protocol layout are read by the runtime where the compiler
 * places them: the {@code i}th word the compiler writes under a name is the one
 * {@code runtime/src/typed.rs} declares as {@code P_<name> = 4 * i}.
 *
 * <p>The layout says where each part of a refusal lies, a call that ended among them, and the
 * runtime writes every typed {@code err} through it. A word added, dropped or moved on one side
 * alone fails this rather than have the runtime write a field where another is laid out.
 */
class TheProtocolLayoutIsReadWhereTheCompilerWritesItTest {

    private static final Pattern DECLARED = Pattern.compile("const P_([A-Z0-9_]+): u32 = (\\d+);");

    @Test
    void readsEachWordAtThePlaceItIsWrittenUnderItsName() throws IOException {
        CanonicalAbi abi = CanonicalAbi.of(new TypedOffering(Map.of(), Map.of(), Map.of(), Map.of()));
        List<String> names = new ArrayList<>(WasmCompiler.protocolWords(abi).keySet());
        Map<String, Integer> placed = new LinkedHashMap<>();
        for (int i = 0; i < names.size(); i++) {
            placed.put(names.get(i), 4 * i);
        }

        assertThat(declared()).containsExactlyEntriesOf(placed);
    }

    private static Map<String, Integer> declared() throws IOException {
        String source = Files.readString(
                Path.of("runtime", "src", "typed.rs"), StandardCharsets.UTF_8);
        Map<String, Integer> found = new LinkedHashMap<>();
        Matcher each = DECLARED.matcher(source);
        while (each.find()) {
            found.put(each.group(1), Integer.parseInt(each.group(2)));
        }
        return found;
    }
}
