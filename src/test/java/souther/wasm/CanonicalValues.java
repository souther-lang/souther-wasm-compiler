package souther.wasm;

import com.dylibso.chicory.runtime.Instance;
import com.dylibso.chicory.runtime.Memory;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import org.jspecify.annotations.Nullable;
import souther.wasm.abi.RuntimeAbi;
import souther.wasm.link.CanonicalAbi;
import souther.wasm.link.Component;
import souther.wasm.link.TypedOffering;
import souther.wasm.link.WitType;
import tools.jackson.databind.JsonNode;

/**
 * A value written as a JSON document laid out as the Canonical ABI lays out the typed one, for a
 * test that calls a typed function or stands behind one with values it states as JSON.
 *
 * <p>Where each part lies is {@link CanonicalAbi}'s answer, the one the module is compiled with,
 * and not worked out again here; what this adds is which part of the document goes there. A
 * product's field is its key, by the name WIT gives it, and an optional field that holds nothing is
 * the key the document does not have; a case of a sum is the {@code type} its document is tagged with
 * and carries the rest of it. A value is read back the same way into the
 * document a JSON export writes for it. A form this does not lay out or read is refused by name
 * rather than taken for something else.
 */
public final class CanonicalValues {

    /**
     * The key a case of a sum is tagged under in a document, which is the only one this lays out or
     * reads: a module whose surface tags a case under another is refused where it is read
     * ({@code BehaviorCases}).
     */
    public static final String TAG = "type";

    /** The two cases an {@code option} is, as {@link CanonicalAbi#caseNumber} names them. */
    private static final String NONE = "none";
    private static final String SOME = "some";

    private final TypedOffering offering;
    private final CanonicalAbi abi;
    /** What each name WIT writes is in the model, which a value read back is written with. */
    private final Map<String, String> names;

    /**
     * @param names each name WIT writes for a declaration or a field, to the model's own name for
     *     it
     */
    public CanonicalValues(TypedOffering offering, Map<String, String> names) {
        this.offering = offering;
        this.abi = CanonicalAbi.of(offering);
        this.names = Map.copyOf(names);
    }

    public CanonicalAbi abi() {
        return abi;
    }

    /** The core values {@code value} of {@code type} is handed over as, in order. */
    public List<Long> flattened(Instance in, @Nullable JsonNode value, WitType type) {
        List<Long> flat = new ArrayList<>();
        switch (resolved(type)) {
            case WitType.Primitive primitive -> {
                switch (primitive.name()) {
                    case "s64", "u64", "s32", "u32" -> flat.add(value.asLong());
                    case "bool" -> flat.add(value.asBoolean() ? 1L : 0L);
                    case "string" -> {
                        int[] text = text(in, value.asString());
                        flat.add((long) text[0]);
                        flat.add((long) text[1]);
                    }
                    default -> throw unwritten(primitive);
                }
            }
            case WitType.Record record -> {
                for (WitType.Field field : record.fields()) {
                    flat.addAll(flattened(in, fieldOf(value, field), field.type()));
                }
            }
            case WitType.OptionOf option -> {
                // Two cases that share the places after the discriminant: nothing held leaves each
                // at nought, and as many of them as what is held takes.
                flat.add((long) abi.caseNumber(type, value == null ? NONE : SOME));
                if (value == null) {
                    abi.flatten(option.present()).forEach(place -> flat.add(0L));
                } else {
                    flat.addAll(flattened(in, value, option.present()));
                }
            }
            case Object other -> throw unwritten(other);
        }
        return flat;
    }

    /** Lays {@code value} of {@code type} out in memory at {@code at}. */
    public void store(Instance in, @Nullable JsonNode value, WitType type, int at) {
        switch (resolved(type)) {
            case WitType.Primitive primitive -> {
                switch (primitive.name()) {
                    case "s64", "u64" -> write(in, at, little(8).putLong(value.asLong()));
                    case "s32", "u32" -> write(in, at, little(4).putInt(value.asInt()));
                    case "bool" -> write(in, at, new byte[] {(byte) (value.asBoolean() ? 1 : 0)});
                    case "string" -> {
                        int[] text = text(in, value.asString());
                        write(in, at, little(8).putInt(text[0]).putInt(text[1]));
                    }
                    default -> throw unwritten(primitive);
                }
            }
            case WitType.Record record -> {
                List<Integer> offsets = abi.offsets(type);
                for (int i = 0; i < record.fields().size(); i++) {
                    WitType.Field field = record.fields().get(i);
                    store(in, fieldOf(value, field), field.type(), at + offsets.get(i));
                }
            }
            case WitType.Variant variant -> {
                String tag = value.path(TAG).asString(null);
                if (tag == null) {
                    throw new IllegalArgumentException(value + " is a case of " + variant.name()
                            + " and says not which");
                }
                int number = abi.caseNumber(type, Component.interfaceName(tag));
                discriminant(in, type, at, number);
                WitType carried = variant.cases().get(number).carries();
                if (carried != null) {
                    store(in, value, carried, at + abi.payloadOffset(type));
                }
            }
            case WitType.Enumeration enumeration ->
                    discriminant(in, type, at, abi.caseNumber(type,
                            Component.interfaceName(value.asString())));
            case WitType.OptionOf option -> {
                discriminant(in, type, at, abi.caseNumber(type, value == null ? NONE : SOME));
                if (value != null) {
                    store(in, value, option.present(), at + abi.payloadOffset(type));
                }
            }
            case Object other -> throw unwritten(other);
        }
    }

    /**
     * Lays {@code value} out where a call out's answer goes: in memory where its type is too wide
     * for one core value, and otherwise as that value in the one eight-byte slot.
     */
    public void answer(Instance in, JsonNode value, WitType type, boolean inMemory, int at) {
        if (inMemory) {
            store(in, value, type, at);
            return;
        }
        List<Long> flat = flattened(in, value, type);
        if (flat.size() != 1) {
            throw new IllegalArgumentException(type + " is said to answer in one core value");
        }
        write(in, at, little(8).putLong(flat.getFirst()));
    }

    /**
     * The document a JSON export writes for the value of {@code type} that lies at {@code at}: a
     * product as an object of its fields, a case of a sum as the object of what it carries tagged
     * with its {@code type}, a case of an enumeration as its name.
     */
    public String read(Instance in, WitType type, int at) {
        Memory memory = in.memory();
        return switch (resolved(type)) {
            case WitType.Primitive primitive -> switch (primitive.name()) {
                case "s64", "u64" -> String.valueOf(memory.readLong(at));
                case "s32", "u32" -> String.valueOf(memory.readInt(at));
                case "bool" -> String.valueOf(numberBelow(2, memory.read(at) & 0xff, type) == 1);
                case "string" -> quoted(textAt(in, at));
                default -> throw unwritten(primitive);
            };
            case WitType.Record record -> {
                List<Integer> offsets = abi.offsets(type);
                StringJoiner fields = new StringJoiner(",", "{", "}");
                for (int i = 0; i < record.fields().size(); i++) {
                    WitType.Field field = record.fields().get(i);
                    int lies = at + offsets.get(i);
                    if (resolved(field.type()) instanceof WitType.OptionOf option) {
                        if (isCase(in, field.type(), lies, NONE)) {
                            continue;
                        }
                        fields.add(quoted(named(field.name())) + ":" + read(in, option.present(),
                                lies + abi.payloadOffset(field.type())));
                        continue;
                    }
                    fields.add(quoted(named(field.name())) + ":"
                            + read(in, field.type(), lies));
                }
                yield fields.toString();
            }
            case WitType.Variant variant -> {
                WitType.Case taken = variant.cases().get(discriminantAt(in, type, at));
                String tag = "{" + quoted(TAG) + ":" + quoted(named(taken.name()));
                if (taken.carries() == null) {
                    yield tag + "}";
                }
                if (!(resolved(taken.carries()) instanceof WitType.Record)) {
                    throw unwritten(taken);
                }
                String carried = read(in, taken.carries(), at + abi.payloadOffset(type));
                yield carried.equals("{}") ? tag + "}" : tag + "," + carried.substring(1);
            }
            case WitType.Enumeration enumeration ->
                    quoted(named(enumeration.cases().get(discriminantAt(in, type, at))));
            case Object other -> throw unwritten(other);
        };
    }

    private String named(String wit) {
        String named = names.get(wit);
        if (named == null) {
            throw new IllegalArgumentException("nothing in the model is named " + wit + " in WIT");
        }
        return named;
    }

    /**
     * Which case the value of {@code type} that lies at {@code at} is. The one place a
     * discriminant is read, and a number that is no case of the type is refused here: a reader
     * that asked only whether it is one case would take every wrong number for the other.
     */
    private int discriminantAt(Instance in, WitType type, int at) {
        Memory memory = in.memory();
        int number = switch (abi.discriminantSize(type)) {
            case 1 -> memory.read(at) & 0xff;
            case 2 -> memory.readShort(at) & 0xffff;
            default -> memory.readInt(at);
        };
        return numberBelow(abi.caseCount(type), number, type);
    }

    private static int numberBelow(int count, int number, WitType type) {
        if (number < 0 || number >= count) {
            throw new AssertionError(Integer.toUnsignedString(number) + " is written where one of "
                    + "the " + count + " cases of " + type + " is");
        }
        return number;
    }

    /** Whether the value of {@code type} that lies at {@code at} is its case {@code name}. */
    private boolean isCase(Instance in, WitType type, int at, String name) {
        return discriminantAt(in, type, at) == abi.caseNumber(type, name);
    }

    /** Whether the {@code result} that lies at {@code at} is its {@code ok}. */
    public boolean isOk(Instance in, WitType result, int at) {
        return isCase(in, result, at, "ok");
    }

    private static final tools.jackson.databind.ObjectMapper JSON =
            tools.jackson.databind.json.JsonMapper.builder().build();

    private static String quoted(String text) {
        return JSON.writeValueAsString(text);
    }

    /**
     * What a lifted function answered at {@code area}: nothing where it answered its {@code ok},
     * and otherwise the reason its call ended, where it ended rather than being refused.
     *
     * @param refusing the {@code result} the function answers
     */
    public Ended endedAt(Instance in, WitType refusing, int area) {
        if (isOk(in, refusing, area)) {
            return null;
        }
        WitType.Named refusal = new WitType.Named(null, TypedOffering.REFUSAL);
        int err = area + abi.payloadOffset(refusing);
        if (!isCase(in, refusal, err, TypedOffering.ENDED)) {
            throw new AssertionError("the call was refused rather than ended");
        }
        return endedRecordAt(in, err + abi.payloadOffset(refusal));
    }

    /** The {@code ended} record that lies at {@code at}, as far as it is a number. */
    public Ended endedRecordAt(Instance in, int at) {
        List<Integer> fields = abi.offsets(new WitType.Named(null, TypedOffering.ENDED));
        return new Ended(in.memory().readInt(at + fields.get(0)),
                in.memory().readInt(at + fields.get(1)),
                in.memory().readLong(at + fields.get(2)),
                in.memory().readLong(at + fields.get(3)));
    }

    /** The text a {@code string} lying at {@code at} holds. */
    public String textAt(Instance in, int at) {
        return in.memory().readString(in.memory().readInt(at), in.memory().readInt(at + 4));
    }

    /**
     * What lays out and reads only what every component's protocol declares, {@code ended} among
     * it: for a component that crosses in JSON and declares none of the model's types.
     */
    public static CanonicalValues ofTheProtocol() {
        return new CanonicalValues(new TypedOffering(Map.of(), Map.of(), Map.of(), Map.of()),
                Map.of());
    }

    /** The record a lifted function answers its call ended with, as far as it is a number. */
    public record Ended(int reason, int descriptor, long aux0, long aux1) {
    }

    /**
     * A field's value in the document: the key whose WIT name is the field's, or null for an
     * optional field the document does not write, which holds nothing.
     */
    private @Nullable JsonNode fieldOf(JsonNode value, WitType.Field field) {
        for (Map.Entry<String, JsonNode> each : value.properties()) {
            if (Component.interfaceName(each.getKey()).equals(field.name())) {
                return each.getValue();
            }
        }
        if (resolved(field.type()) instanceof WitType.OptionOf) {
            return null;
        }
        throw new IllegalArgumentException(value + " has no " + field.name());
    }

    private Object resolved(WitType type) {
        WitType at = type;
        while (at instanceof WitType.Named name) {
            WitType.Declaration declaration = offering.declarationOf(name);
            if (!(declaration instanceof WitType.Alias alias)) {
                return declaration;
            }
            at = alias.of();
        }
        return at;
    }

    private void discriminant(Instance in, WitType type, int at, int number) {
        int size = abi.discriminantSize(type);
        ByteBuffer written = little(size);
        switch (size) {
            case 1 -> written.put((byte) number);
            case 2 -> written.putShort((short) number);
            default -> written.putInt(number);
        }
        write(in, at, written);
    }

    private static int[] text(Instance in, String text) {
        byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
        int at = (int) in.export(RuntimeAbi.ALLOC).apply(Math.max(utf8.length, 1))[0];
        in.memory().write(at, utf8);
        return new int[] {at, utf8.length};
    }

    private static ByteBuffer little(int size) {
        return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static void write(Instance in, int at, ByteBuffer written) {
        write(in, at, written.array());
    }

    private static void write(Instance in, int at, byte[] bytes) {
        in.memory().write(at, bytes);
    }

    private static IllegalArgumentException unwritten(Object form) {
        return new IllegalArgumentException("a value of " + form + " is not one this lays out");
    }
}
