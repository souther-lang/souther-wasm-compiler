// What a page reads of a value the module wrote holds what the module wrote and nothing JavaScript
// gives every object: a record holds every field its type declares, nothing as null, whatever the
// field is called, and a map is a Map, whatever its keys are. What a page reads it hands back as it
// is, and the module reads the value it wrote. None of these starts a compiler; the values are
// written and read as Raoh writes and parses JSON, every object a Map.

import assert from "node:assert/strict";
import { describe, it } from "node:test";
import { JsonNumber, parse, stringify } from "@raoh/core";
import { type Shape, type Surface } from "../src/surface.ts";
import { AS_TYPED, Values } from "../src/values.ts";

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
      cases: [NOTE], form: { is: "discriminated", tag: "type", contents: "value" },
    },
    {
      module: "m", name: "Tally", by: "module", published: true, is: "product", rules: [],
      fields: [{ name: "counts", type: COUNTS }, { name: "notes", type: { is: "list", of: NOTE } }],
    },
  ],
} satisfies Surface;

const VALUES = new Values(SURFACE);

/** What the module wrote, as Raoh parses it. */
function written(json: string): unknown {
  return parse(json);
}

/** `value` handed back to the module and read as what it wrote again. */
function again(shape: Shape, value: unknown): unknown {
  return VALUES.read(shape, parse(stringify(value)));
}

const COUNTED = '{"__proto__":1,"constructor":2,"a":3}';

describe("a value the module wrote", () => {
  it("holds every field its type declares as its own, nothing as null, whatever the field is called", () => {
    const note = VALUES.read(NOTE, written('{"body":"b"}')) as Record<string, unknown>;
    const said = VALUES.read(SAID, written('{"type":"Note","body":"b"}')) as Record<string, unknown>;

    assert.ok(INHERITED_FIELDS.includes("toString") && INHERITED_FIELDS.includes("constructor"));
    for (const read of [note, said]) {
      for (const name of ["title", ...INHERITED_FIELDS]) {
        assert.equal(Object.hasOwn(read, name), true, name);
        assert.equal(read[name], null, name);
      }
      assert.equal(read.body, "b");
    }
    assert.deepEqual(Object.keys(note), ["body", "title", ...INHERITED_FIELDS]);
    assert.deepEqual(Object.keys(said), ["type", "body", "title", ...INHERITED_FIELDS]);
  });

  it("reads a map as a Map, which answers nothing for a key it does not hold, whatever the key is", () => {
    const map = VALUES.read(COUNTS, written(COUNTED)) as ReadonlyMap<string, unknown>;

    assert.ok(map instanceof Map);
    assert.deepEqual([...map], [["__proto__", 1n], ["constructor", 2n], ["a", 3n]]);
    for (const name of INHERITED.filter((each) => each !== "__proto__" && each !== "constructor")) {
      assert.equal(map.get(name), undefined, name);
      assert.equal(map.has(name), false, name);
    }
  });

  it("is what the module reads again when a page hands it back", () => {
    const cases: [Shape, string][] = [
      [NOTE, '{"body":"b","toString":"t"}'],
      [NOTE, '{"body":"b"}'],
      [SAID, '{"type":"Note","body":"b","constructor":"c"}'],
      [COUNTS, COUNTED],
      [TALLY, `{"counts":${COUNTED},"notes":[{"body":"b"},{"body":"c","valueOf":"v"}]}`],
    ];
    for (const [shape, json] of cases) {
      const read = VALUES.read(shape, written(json));
      assert.deepStrictEqual(again(shape, read), read, json);
    }
  });
});

describe("a value a form gives", () => {
  it("reads a map's text as the numbers it spells, from a Map or an object, and every key a page gave", () => {
    for (const given of [new Map([["__proto__", "1"], ["constructor", "2"]]),
      Object.fromEntries([["__proto__", "1"], ["constructor", "2"]])]) {
      const typed = VALUES.typed(COUNTS, given, AS_TYPED);
      assert.ok(typed instanceof Map);
      assert.deepEqual([...typed], [["__proto__", new JsonNumber("1")], ["constructor", new JsonNumber("2")]]);
    }
  });

  it("reads the fields of a record a page gave as a Map, and a map inside it", () => {
    const typed = VALUES.typed(TALLY, new Map<string, unknown>([["counts", new Map([["a", "3"]])], ["notes", []]]),
      AS_TYPED);

    assert.equal(stringify(typed), '{"counts":{"a":3},"notes":[]}');
  });
});
