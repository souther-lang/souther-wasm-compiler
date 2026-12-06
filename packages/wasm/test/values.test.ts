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
import { AS_GIVEN, AS_HELD, AS_TYPED, REPRESENTATION, Values } from "../src/values.ts";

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
      cases: [NOTE, INT], form: { is: "discriminated", tag: "type", contents: "value" },
    },
    {
      module: "m", name: "Tally", by: "module", published: true, is: "product", rules: [],
      fields: [{ name: "counts", type: COUNTS }, { name: "notes", type: { is: "list", of: NOTE } }],
    },
  ],
} satisfies Surface;

const VALUES = new Values(SURFACE);

/** `value`, held by a page, handed to the module and read as what it wrote again. */
function again(shape: Shape, value: unknown): unknown {
  return VALUES.read(shape, parse(stringify(VALUES.given(shape, value, AS_HELD))));
}

/** What the module is handed of `value`, a page's value of `shape`. */
function handed(shape: Shape, value: unknown): string {
  return stringify(VALUES.given(shape, value, AS_HELD));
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
    assert.throws(() => VALUES.read(INT, parse('"1"')), /"1" where a int is/);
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

describe("a value a page hands over", () => {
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

  // A value of the binding's types is what its type reads of it; one nothing typed is handed over
  // whole, and what is no field of its type is the model's to refuse.
  it("is its fields where it is typed, and everything it holds where it is not", () => {
    const extra = { body: "b", other: 1 };
    assert.equal(handed(NOTE, extra), '{"body":"b"}');
    assert.equal(stringify(VALUES.given(NOTE, extra, AS_GIVEN)), '{"body":"b","other":1}');
  });

  it("reads a form's text as the numbers it spells, in a map given as a Map or as an object", () => {
    for (const given of [new Map([["__proto__", "1"]]), Object.fromEntries([["__proto__", "1"]])]) {
      assert.deepEqual([...VALUES.given(COUNTS, given, AS_TYPED) as Map<string, unknown>],
        [["__proto__", new JsonNumber("1")]]);
    }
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
      ...bindingFor(surface, "f", "rt").split("\n").filter((line) => line.startsWith("export type")),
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
