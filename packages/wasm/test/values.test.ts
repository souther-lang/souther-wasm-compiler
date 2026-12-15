// What a page reads of a value the module wrote holds what the module wrote and nothing JavaScript
// gives every object: a record holds every field its type declares, nothing as null, whatever the
// field is called, and a map is a Map, whatever its keys are. What a page hands over is written by
// its type, whatever object meets it, and the module reads the value the page held. None of these
// starts a compiler; the values are written and read as Raoh writes and parses JSON.

import assert from "node:assert/strict";
import { inspect } from "node:util";
import { describe, it } from "node:test";
import { JsonNumber, parse, stringify } from "@raoh/core";
import { bindingFor } from "../src/generate.ts";
import { type Shape, type Surface } from "../src/surface.ts";
import { ProtocolViolation } from "../src/protocol.ts";
import { REPRESENTATION, Values } from "../src/values.ts";

/** Every name `Object.prototype` answers for, which a key may be called. */
const INHERITED = Object.getOwnPropertyNames(Object.prototype);

/** The ones a field may be called: a model's name does not start with `_`. */
const INHERITED_FIELDS = INHERITED.filter((name) => !name.startsWith("_"));

const STRING: Shape = { is: "scalar", scalar: "string" };
const INT: Shape = { is: "scalar", scalar: "int" };
const NOTE: Shape = { is: "declared", module: "m", name: "Note" };
const SAID: Shape = { is: "declared", module: "m", name: "Said" };
const COUNTS: Shape = { is: "map", key: STRING, value: INT };
const TALLY: Shape = { is: "declared", module: "m", name: "Tally" };
const GONE: Shape = { is: "declared", module: "m", name: "Gone" };

const SURFACE = {
  version: 5,
  modules: [],
  declarations: [
    {
      module: "m", name: "Note", by: "module", published: true, is: "product", rules: [],
      fields: [{ name: "body", type: STRING }, { name: "title", type: { is: "option", of: STRING } },
        ...INHERITED_FIELDS.map((name) => ({ name, type: { is: "option", of: STRING } as Shape }))],
    },
    {
      module: "m", name: "Said", by: "module", published: true, is: "sum",
      cases: [NOTE, GONE, INT], form: { is: "discriminated", tag: "type", contents: "value" },
    },
    { module: "m", name: "Gone", by: "module", published: true, is: "unit" },
    {
      module: "m", name: "Tally", by: "module", published: true, is: "product", rules: [],
      fields: [{ name: "counts", type: COUNTS }, { name: "notes", type: { is: "list", of: NOTE } }],
    },
  ],
} satisfies Surface;

const VALUES = new Values(SURFACE);

/** `value`, held by a page, handed to the module and read as what it wrote again. */
function again(shape: Shape, value: unknown): unknown {
  return VALUES.read(shape, parse(stringify(VALUES.written(shape, value))));
}

/** What the module is handed of `value`, a page's value of `shape`. */
function handed(shape: Shape, value: unknown): string {
  return stringify(VALUES.written(shape, value));
}

/** What a form hands the module of `value`, read as `shape`. */
function formed(shape: Shape, value: unknown, emptyAsNothing = false): string {
  return stringify(VALUES.formed(shape, value, emptyAsNothing));
}

/**
 * A plain object whose every member is a getter, and how many times each was read: what a value
 * read once a member reads it once.
 */
function counted(members: Record<string, unknown>): [object, Map<string, number>] {
  const reads = new Map<string, number>();
  const value = {};
  for (const [name, each] of Object.entries(members)) {
    Object.defineProperty(value, name, {
      enumerable: true,
      get: () => {
        reads.set(name, (reads.get(name) ?? 0) + 1);
        return each;
      },
    });
  }
  return [value, reads];
}

const COUNTED = '{"__proto__":1,"constructor":2,"a":3}';

describe("a value the module wrote", () => {
  it("holds every field its type declares as its own, nothing as null, whatever the field is called", () => {
    const note = VALUES.read(NOTE, parse('{"body":"b"}')) as Record<string, unknown>;
    const said = VALUES.read(SAID, parse('{"type":"Note","body":"b"}')) as Record<string, unknown>;

    assert.ok(INHERITED_FIELDS.includes("toString") && INHERITED_FIELDS.includes("constructor"));
    for (const read of [note, said]) {
      for (const name of ["title", ...INHERITED_FIELDS]) {
        assert.equal(Object.hasOwn(read, name), true, name);
        assert.equal(read[name], null, name);
      }
    }
    assert.deepEqual(Object.keys(said), ["type", "body", "title", ...INHERITED_FIELDS]);
  });

  // A required field left out and a value of another kind are no value of the type, which a module
  // never writes: read as nothing, they would be a value no page could tell from one it wrote.
  it("is refused where it is no value of its type", () => {
    assert.throws(() => VALUES.read(NOTE, parse("{}")), /left out body/);
    assert.throws(() => VALUES.read(INT, parse('"1"')), /"1" where an Int is/);
  });

  // Each of these is what no runtime writes, and each would be read as a value a page cannot tell
  // from one it did write, were it not refused where it is read.
  it("is refused where it is written as no runtime writes it, as a protocol violation", () => {
    const DATE: Shape = { is: "scalar", scalar: "date" };
    const cases: [Shape, string, RegExp][] = [
      [NOTE, '{"body":"b","other":"o"}', /wrote "other" in a/],
      [NOTE, '{"body":"b","title":null}', /wrote null where a String is$/],
      [SAID, '{"type":"Note","body":"b","other":"o"}', /wrote "other" in a/],
      [SAID, '{"type":"Gone","body":"b"}', /wrote "body" in a/],
      [SAID, '{"type":"Int","value":1,"other":2}', /wrote "other" in a/],
      [SAID, '{"type":"Int"}', /left out value, which the case Int holds its value under$/],
      [SAID, '{"type":"int","value":1}', /a case tagged "int", which is none of its type's$/],
      [{ is: "declared", module: "m", name: "Gone" }, '{"other":1}', /wrote "other" in a/],
      [{ is: "list", of: INT }, '{"0":1}', /where its type has an array$/],
      [DATE, '"2024-02-30"', /where a Date is$/],
      [DATE, "20240101", /where a Date is$/],
      [{ is: "scalar", scalar: "decimal" }, '"1.0"', /where a Decimal is$/],
      [{ is: "scalar", scalar: "bool" }, "0", /where a Bool is$/],
      [{ is: "map", key: DATE, value: INT }, '{"2024-13-01":1}', /the key "2024-13-01" in a map keyed by a Date$/],
    ];
    for (const [shape, json, said] of cases) {
      assert.throws(() => VALUES.read(shape, parse(json)),
        (thrown) => thrown instanceof ProtocolViolation && said.test(thrown.message), json);
    }
    assert.equal(String(VALUES.read(DATE, parse('"+10000-01-01"'))), "+10000-01-01");
  });

  it("reads a map as a Map, which answers nothing for a key it does not hold, whatever the key is", () => {
    const map = VALUES.read(COUNTS, parse(COUNTED)) as ReadonlyMap<string, unknown>;

    assert.deepEqual([...map], [["__proto__", 1n], ["constructor", 2n], ["a", 3n]]);
    for (const name of INHERITED.filter((each) => each !== "__proto__" && each !== "constructor")) {
      assert.equal(map.get(name), undefined, name);
    }
  });

  it("is what the module reads again when a page hands it back", () => {
    const cases: [Shape, string][] = [
      [NOTE, '{"body":"b","toString":"t"}'],
      [SAID, '{"type":"Note","body":"b","constructor":"c"}'],
      [SAID, '{"type":"Int","value":1}'],
      [TALLY, `{"counts":${COUNTED},"notes":[{"body":"b"},{"body":"c","valueOf":"v"}]}`],
    ];
    for (const [shape, json] of cases) {
      const read = VALUES.read(shape, parse(json));
      assert.deepStrictEqual(again(shape, read), read, json);
    }
  });
});

describe("a value of the binding's types", () => {
  // A TypeScript type is met by what a value answers, so a map is what iterating it gives and a
  // field what reading it answers, and neither is lost on its way to the module.
  it("is what its type reads of it, whatever object meets the type", () => {
    class Entries implements Iterable<[string, bigint]> {
      [Symbol.iterator]() {
        return new Map([["a", 1n]])[Symbol.iterator]();
      }
    }
    class Titled {
      readonly body = "b";
      get title() {
        return "t";
      }
    }
    assert.equal(handed(COUNTS, new Entries()), '{"a":1}');
    assert.equal(handed(NOTE, new Titled()), '{"body":"b","title":"t"}');
    // What every object has under a field's name is no field of the value's.
    assert.equal(handed(NOTE, { body: "b" }), '{"body":"b"}');
    assert.throws(() => handed(COUNTS, new Set(["a"])), /its entries/);
  });

  // What a structural type admits beyond its fields is no part of the value, wherever the record
  // stands: on its own, as a case of a sum, or a unit, which holds nothing.
  it("is what its type declares and nothing else it holds, wherever it stands", () => {
    assert.equal(handed(NOTE, { body: "b", other: 1n }), '{"body":"b"}');
    assert.equal(handed(SAID, { type: "Note", body: "b", other: 1n }), '{"type":"Note","body":"b"}');
    assert.equal(handed(SAID, { type: "Gone", value: 1n }), '{"type":"Gone"}');
    assert.equal(handed(GONE, { value: 1n }), "{}");
  });

  // Whatever object meets a record's type, what is written of it is what TypeScript reads of its
  // fields: an own property, a getter or data a prototype holds, of a Map or of anything else.
  it("is what TypeScript reads of each field, however the object holds it", () => {
    class Titled {
      readonly body = "b";
      get title() {
        return "t";
      }
    }
    class Prototyped {
      readonly body = "b";
      declare readonly title: string;
    }
    Object.defineProperty(Prototyped.prototype, "title", { value: "t" });
    class Mapped extends Map<string, bigint> {
      readonly body = "b";
      readonly title = "t";
    }
    const bare = Object.assign(Object.create(null) as object, { body: "b", title: "t" });
    const inherited = Object.assign(Object.create({ title: "t" }) as object, { body: "b" });
    const proxied = new Proxy({ body: "b", title: "t" }, {});
    for (const each of [new Titled(), new Prototyped(), new Mapped([["body", 1n]]), bare, inherited, proxied]) {
      const read = each as { body: string; title: string };
      assert.deepEqual([read.body, read.title], ["b", "t"]);
      assert.equal(handed(NOTE, each), '{"body":"b","title":"t"}', each.constructor?.name ?? "no prototype");
    }
  });

  // An array's hole is no element of nothing: it is left for Raoh, which refuses it.
  it("leaves a hole in an array a hole", () => {
    assert.throws(() => handed({ is: "list", of: { is: "option", of: INT } }, new Array(1)), /no element at 0/);
  });

  it("reads each member once, a getter's included", () => {
    let reads = 0;
    class Read {
      get type() {
        reads += 1;
        return "Note";
      }
      get body() {
        reads += 1;
        return "b";
      }
    }
    assert.equal(handed(SAID, new Read()), '{"type":"Note","body":"b"}');
    assert.equal(reads, 2);
  });
});

// A value nothing typed is the model's to judge, and what it was handed is all it judges: a form's
// value is read as Raoh reads it, its text where a number or a yes or no is read as what it spells,
// and nothing else. Every shape is asked of values of every kind, a JSON array where it has an
// object and the other way round, members its type does not declare, and a case of each kind.
describe("a form's value", () => {
  const SHAPES: Shape[] = [STRING, INT, NOTE, SAID, GONE, COUNTS, TALLY, { is: "list", of: INT },
    { is: "set", of: NOTE }, { is: "option", of: COUNTS }];
  const KINDS: unknown[] = [null, true, "x", 1n, [], [1n], [["a", 1n], ["a", 2n]], {}, new Map(),
    new Map([["a", "x"]]), { body: "b", other: 1n }, { type: "Note", body: "b", other: 1n },
    { type: "Gone", value: 1n }, { type: "Int", value: "x", other: 1n }, { type: "None" },
    { counts: [["a", 1n]], notes: { body: "b" }, other: 1n }, [{ body: "b", other: 1n }], ...observed()];

  /**
   * Objects JavaScript can be asked of in more than one way, each holding text where a field is:
   * a `Map` whose iterator and `entries()` answer differently, a `Map` with members of its own, an
   * instance whose field a prototype's getter answers, an own getter, no prototype, a member that
   * is `undefined`, and an array with a hole.
   */
  function observed(): unknown[] {
    class Filtered extends Map<string, string> {
      override [Symbol.iterator](): MapIterator<[string, string]> {
        return new Map<string, string>().entries();
      }
    }
    class Owning extends Map<string, string> {
      readonly body = "b";
    }
    class Titled {
      readonly body = "b";
      get title() {
        return "t";
      }
    }
    const [getter] = counted({ body: "b" });
    return [new Filtered([["body", "b"], ["type", "Note"]]), new Owning([["title", "t"]]), new Titled(), getter,
      Object.assign(Object.create(null) as object, { body: "b" }), { body: "b", title: undefined },
      new Map([["body", "b"], ["title", undefined]]), new Array(1)];
  }

  /** What Raoh writes of `value`, or what it says when it refuses it. */
  function outcome(write: () => string): string {
    try {
      return write();
    } catch (refused) {
      return `refused: ${(refused as Error).message}`;
    }
  }

  // Raoh is what says what a value nothing typed is, so what a form hands over is held to what
  // Raoh writes of the value as it was given.
  it("is handed over as Raoh reads it, whatever kind it is where its type has any other", () => {
    for (const shape of SHAPES) {
      for (const value of KINDS) {
        for (const emptyAsNothing of [false, true]) {
          assert.equal(outcome(() => formed(shape, value, emptyAsNothing)), outcome(() => stringify(value)),
            `${JSON.stringify(shape)} of ${outcome(() => stringify(value))}`);
        }
      }
    }
  });

  it("reads text as the number or yes or no it spells where its type has one, and nothing else", () => {
    assert.equal(formed(TALLY, { counts: new Map([["__proto__", "1"]]), notes: [{ body: "2" }] }),
      '{"counts":{"__proto__":1},"notes":[{"body":"2"}]}');
    assert.equal(formed(COUNTS, Object.fromEntries([["__proto__", "1"]])), '{"__proto__":1}');
    assert.equal(formed(SAID, { type: "Int", value: "1.0", other: "1" }), '{"type":"Int","value":1.0,"other":"1"}');
    assert.equal(formed({ is: "option", of: INT }, ""), '""');
    assert.equal(formed({ is: "option", of: INT }, "", true), "null");
  });

  // A getter is code, and Raoh runs none of a value nothing typed: it refuses the value instead,
  // and so nothing of the value is read on its way to that refusal either.
  it("runs no getter, leaving a value holding one for Raoh to refuse", () => {
    const [note, noted] = counted({ type: "Note", body: "b", other: "1" });
    const [counts, counting] = counted({ a: "1" });
    const listed = ["1"];
    Object.defineProperty(listed, 0, { get: () => counting.set("element", 1) && "1", enumerable: true });
    for (const [shape, value] of [[SAID, note], [COUNTS, counts], [{ is: "list", of: INT }, listed]] as const) {
      assert.throws(() => formed(shape, value), /is a getter, which is code and no value of the input model/);
    }
    assert.deepEqual([...noted.values(), ...counting.values()], []);
  });
});

// What a binding's types say and what this package reads values as is the representation a binding
// is written for and refused by. What it is for every kind of type is held here, against the number
// it goes by: a change to either is a change to the representation, and takes the next number.
describe("the representation", () => {
  it("is the one its number says", () => {
    const at = (name: string): Shape => ({ is: "declared", module: "r", name });
    const surface = {
      version: 5,
      modules: [],
      declarations: [
        {
          module: "r", name: "P", by: "module", published: true, is: "product", rules: [], fields: [
            { name: "s", type: STRING }, { name: "o", type: { is: "option", of: INT } },
            { name: "d", type: { is: "scalar", scalar: "decimal" } },
            { name: "m", type: { is: "map", key: at("K"), value: { is: "list", of: { is: "scalar", scalar: "bool" } } } },
          ],
        },
        { module: "r", name: "K", by: "module", published: true, is: "newtype", wraps: STRING, rules: [] },
        { module: "r", name: "N", by: "module", published: true, is: "newtype", wraps: { is: "set", of: INT }, rules: [] },
        { module: "r", name: "U", by: "module", published: true, is: "unit" },
        { module: "r", name: "V", by: "module", published: true, is: "unit" },
        { module: "r", name: "E", by: "module", published: true, is: "sum", cases: [at("U"), at("V")], form: { is: "enumeration" } },
        {
          module: "r", name: "S", by: "module", published: true, is: "sum", cases: [at("P"), at("U"), INT],
          form: { is: "discriminated", tag: "type", contents: "value" },
        },
      ],
    } satisfies Surface;
    const values = new Values(surface);
    const shown = (value: unknown): string => inspect(value, { breakLength: Infinity });
    const said = [
      ...bindingFor(surface, { surface: "f", representation: REPRESENTATION }, "rt").split("\n")
        .filter((line) => line.startsWith("export type")),
      shown(values.read(at("S"), parse('{"type":"P","s":"x","d":1.50,"m":{"k":[true]}}'))),
      shown(values.read(at("S"), parse('{"type":"U"}'))),
      shown(values.read(at("S"), parse('{"type":"Int","value":2}'))),
      shown(values.read(at("N"), parse("[1]"))),
      shown(values.read(at("E"), parse('"V"'))),
    ];
    assert.deepEqual({ representation: REPRESENTATION, said }, {
      representation: 2,
      said: [
        "export type r$P = { readonly s: string; readonly o: bigint | null; readonly d: souther.Decimal; readonly m: ReadonlyMap<r$K, readonly (boolean)[]> };",
        "export type r$K = string;",
        "export type r$N = readonly (bigint)[];",
        "export type r$U = { readonly [key: string]: never };",
        "export type r$V = { readonly [key: string]: never };",
        'export type r$E = "U" | "V";',
        'export type r$S = ({ readonly type: "P" } & r$P) | { readonly type: "U" } | { readonly type: "Int"; readonly value: bigint };',
        "{ type: 'P', s: 'x', o: null, d: Decimal [@raoh/core Decimal] { coefficient: 150n, scale: 2 }, m: Map(1) { 'k' => [ true ] } }",
        "{ type: 'U' }",
        "{ type: 'Int', value: 2n }",
        "[ 1n ]",
        "'V'",
      ],
    });
  });
});
