// What a page reads of a value the module wrote holds what the module wrote and nothing JavaScript
// gives every object: a field the module left out and a key a map does not hold read as nothing,
// whatever they are called. None of these starts a compiler; the values are written as Raoh's parse
// reads JSON, every object a Map.

import assert from "node:assert/strict";
import { describe, it } from "node:test";
import { type Shape, type Surface } from "../src/surface.ts";
import { Values } from "../src/values.ts";

/** Every name `Object.prototype` answers for, which a key may be called. */
const INHERITED = Object.getOwnPropertyNames(Object.prototype);

/** The ones a field may be called: a model's name does not start with `_`. */
const INHERITED_FIELDS = INHERITED.filter((name) => !name.startsWith("_"));

const STRING: Shape = { is: "scalar", scalar: "string" };

const SURFACE = {
  version: 5,
  modules: [],
  declarations: [
    {
      module: "m", name: "Note", by: "module", published: true, is: "product", rules: [],
      fields: [{ name: "body", type: STRING },
        ...INHERITED_FIELDS.map((name) => ({ name, type: { is: "option", of: STRING } as Shape }))],
    },
    {
      module: "m", name: "Said", by: "module", published: true, is: "sum",
      cases: [{ is: "declared", module: "m", name: "Note" }],
      form: { is: "discriminated", tag: "type", contents: "value" },
    },
  ],
} satisfies Surface;

const VALUES = new Values(SURFACE);

describe("a value the module wrote", () => {
  it("reads a field it left out as nothing, whatever the field is called", () => {
    const note = VALUES.read({ is: "declared", module: "m", name: "Note" }, new Map([["body", "b"]])) as
      Record<string, unknown>;
    const said = VALUES.read({ is: "declared", module: "m", name: "Said" },
      new Map([["type", "Note"], ["body", "b"]])) as Record<string, unknown>;

    assert.ok(INHERITED_FIELDS.includes("toString") && INHERITED_FIELDS.includes("constructor"));
    for (const name of INHERITED_FIELDS) {
      assert.equal(note[name], undefined, name);
      assert.equal(said[name], undefined, name);
    }
    assert.equal(note.body, "b");
    assert.equal(said.type, "Note");
  });

  it("keeps a record whose fields are not the prototype's as plain as it was", () => {
    const shape: Shape = { is: "declared", module: "m", name: "Note" };
    const plain = new Values({
      version: 5,
      modules: [],
      declarations: [{
        module: "m", name: "Note", by: "module", published: true, is: "product", rules: [],
        fields: [{ name: "body", type: STRING }, { name: "title", type: { is: "option", of: STRING } }],
      }],
    }).read(shape, new Map([["body", "b"]]));

    assert.deepStrictEqual(plain, { body: "b" });
  });

  it("reads a key a map does not hold as nothing, and every key it holds as what it holds", () => {
    const map = VALUES.read({ is: "map", key: STRING, value: STRING },
      new Map([["a", "1"], ["__proto__", "2"], ["constructor", "3"]])) as Record<string, unknown>;

    for (const name of INHERITED.filter((each) => each !== "__proto__" && each !== "constructor")) {
      assert.equal(map[name], undefined, name);
      assert.equal(name in map, false, name);
    }
    assert.deepEqual(Object.entries(map), [["a", "1"], ["__proto__", "2"], ["constructor", "3"]]);
    assert.equal(JSON.stringify(map), '{"a":"1","__proto__":"2","constructor":"3"}');
  });
});
