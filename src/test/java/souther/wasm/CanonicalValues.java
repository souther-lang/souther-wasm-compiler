package souther.wasm;

import com.dylibso.chicory.runtime.Instance;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
 * product's field is its key, by the name WIT gives it; a case of a sum is the {@code type} its
 * document is tagged with and carries the rest of it. A form this does not write is refused by
 * name rather than laid out as something else.
 */
public final class CanonicalValues {

    private final TypedOffering offering;
    private final CanonicalAbi abi;

    public CanonicalValues(TypedOffering offering) {
        this.offering = offering;
        this.abi = CanonicalAbi.of(offering);
    }

    public CanonicalAbi abi() {
        return abi;
    }

    /** The core values {@code value} of {@code type} is handed over as, in order. */
    public List<Long> flattened(Instance in, JsonNode value, WitType type) {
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
            case Object other -> throw unwritten(other);
        }
        return flat;
    }

    /** Lays {@code value} of {@code type} out in memory at {@code at}. */
    public void store(Instance in, JsonNode value, WitType type, int at) {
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
                String tag = value.path("type").asString(null);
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
     * What a lifted function answered at {@code area}: nothing where it answered its {@code ok},
     * and otherwise the reason its call ended, where it ended rather than being refused.
     *
     * @param refusing the {@code result} the function answers
     */
    public Ended endedAt(Instance in, WitType refusing, int area) {
        if ((in.memory().read(area) & 0xff) == 0) {
            return null;
        }
        WitType.Named refusal = new WitType.Named(null, TypedOffering.REFUSAL);
        int err = area + abi.payloadOffset(refusing);
        int which = in.memory().read(err) & 0xff;
        if (which != abi.caseNumber(refusal, TypedOffering.ENDED)) {
            throw new AssertionError("the call was refused rather than ended");
        }
        int ended = err + abi.payloadOffset(refusal);
        List<Integer> fields = abi.offsets(new WitType.Named(null, TypedOffering.ENDED));
        return new Ended(in.memory().readInt(ended + fields.get(0)),
                in.memory().readInt(ended + fields.get(1)),
                in.memory().readLong(ended + fields.get(2)),
                in.memory().readLong(ended + fields.get(3)));
    }

    /** The record a lifted function answers its call ended with, as far as it is a number. */
    public record Ended(int reason, int descriptor, long aux0, long aux1) {
    }

    /** A field's value in the document: the key whose WIT name is the field's. */
    private static JsonNode fieldOf(JsonNode value, WitType.Field field) {
        for (Map.Entry<String, JsonNode> each : value.properties()) {
            if (Component.interfaceName(each.getKey()).equals(field.name())) {
                return each.getValue();
            }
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
