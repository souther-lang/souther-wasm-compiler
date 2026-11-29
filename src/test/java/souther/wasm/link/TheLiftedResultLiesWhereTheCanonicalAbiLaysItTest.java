package souther.wasm.link;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Where the runtime writes each word of a JSON component's {@code result<string, ended>} is where
 * the Canonical ABI lays out the record {@link Component#RECORDS} declares.
 *
 * <p>The record is declared once in Java and written once in Rust ({@code __souther_lift_ended},
 * {@code LIFTED_*} in {@code runtime/src/lib.rs}), and a host reads it by the WIT the first
 * writes. So every {@code LIFTED_*} word is worked out here from the record, field by field, and
 * a field added on either side without the other fails this.
 */
class TheLiftedResultLiesWhereTheCanonicalAbiLaysItTest {

    private static final Pattern LIFTED =
            Pattern.compile("const (LIFTED_[A-Z0-9_]+): (?:u32|usize) = (\\d+);");

    private static final CanonicalAbi ABI = CanonicalAbi.of(
            new TypedOffering(Map.of(), Map.of(), Map.of(), Map.of()));

    @Test
    void writesEveryWordWhereTheRecordItDeclaresLaysItOut() throws IOException {
        WitType ended = asTuple(Component.ENDED);
        WitType result = new WitType.ResultOf(WitType.STRING, ended);
        int payload = ABI.payloadOffset(result);

        Map<String, Integer> expected = new TreeMap<>();
        expected.put("LIFTED_OK_AT", payload);
        expected.put("LIFTED_OK_LENGTH", payload + 4);
        expected.put("LIFTED_BYTES", ABI.size(result));
        List<Component.Field> fields = declared(Component.ENDED).fields();
        List<Integer> at = ABI.offsets(ended);
        for (int i = 0; i < fields.size(); i++) {
            Component.Field field = fields.get(i);
            int where = payload + at.get(i);
            expected.put(constant(field.name()), where);
            switch (field.held()) {
                case Component.Held.OptionalText said -> text(expected, field.name(),
                        where + ABI.payloadOffset(new WitType.OptionOf(WitType.STRING)));
                case Component.Held.Optional optional -> {
                    WitType inner = asTuple(optional.record());
                    int inside = where + ABI.payloadOffset(new WitType.OptionOf(inner));
                    List<Component.Field> innerFields = declared(optional.record()).fields();
                    List<Integer> innerAt = ABI.offsets(inner);
                    for (int j = 0; j < innerFields.size(); j++) {
                        text(expected, innerFields.get(j).name(), inside + innerAt.get(j));
                    }
                }
                default -> {
                }
            }
        }

        assertThat(written()).isEqualTo(expected);
    }

    private static void text(Map<String, Integer> expected, String name, int at) {
        expected.put(constant(name) + "_AT", at);
        expected.put(constant(name) + "_LENGTH", at + 4);
    }

    private static String constant(String field) {
        return "LIFTED_" + field.toUpperCase(Locale.ROOT).replace('-', '_');
    }

    /** The record as a tuple of what its fields hold, which the Canonical ABI lays out alike. */
    private static WitType asTuple(String record) {
        List<WitType> members = new ArrayList<>();
        for (Component.Field field : declared(record).fields()) {
            members.add(switch (field.held()) {
                case Component.Held.Text text -> WitType.STRING;
                case Component.Held.Number number -> WitType.U32;
                case Component.Held.Word word -> WitType.U64;
                case Component.Held.OptionalText said -> new WitType.OptionOf(WitType.STRING);
                case Component.Held.Optional optional ->
                        new WitType.OptionOf(asTuple(optional.record()));
            });
        }
        return new WitType.TupleOf(members);
    }

    private static Component.Declared declared(String name) {
        return Component.RECORDS.stream().filter(each -> each.name().equals(name))
                .findFirst().orElseThrow();
    }

    /** The words the runtime declares, less the two cases, which are numbers and not places. */
    private static Map<String, Integer> written() throws IOException {
        String source = Files.readString(Path.of("runtime", "src", "lib.rs"), StandardCharsets.UTF_8);
        Map<String, Integer> found = new TreeMap<>();
        Matcher each = LIFTED.matcher(source);
        while (each.find()) {
            found.put(each.group(1), Integer.parseInt(each.group(2)));
        }
        return found;
    }
}
