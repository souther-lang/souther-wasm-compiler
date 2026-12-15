// What a module says of itself, read once where it is loaded, so that nothing after asks again
// whether it holds. A surface the compiler writes is read as it is written; one it never writes is
// refused there, saying what is wrong with it, and not misread by whatever reads it next.

import assert from "node:assert/strict";
import { describe, it } from "node:test";
import { readSurface, SURFACE_VERSION } from "../src/surface.ts";
import { surfaceOf } from "../src/index.ts";
import { compiled } from "./compiled.ts";

/**
 * A model writing every form the surface has: a product, a newtype, both forms of a sum, a unit,
 * every collection, an optional where a field is and where an element is, a map under each kind of
 * key, a union nobody named, a behavior the caller supplies, rules on what an answer keeps, a
 * composition, and a behavior the module keeps to itself.
 */
const EVERY_FORM = `module every exposing ( Code, Shape, Colour, Nothing, Wide, Missing, Point, Line,
                        price, injected, pick, composed, sizes )

data Code = String
    invariant written = String.length(value) > 0

data Point = { x: Int }
data Line = { from: Point }
data Nothing
data Shape = Point | Line | Code | Nothing
data Colour = Red | Green
data Red
data Green
data Missing

data Wide =
    { code: Code
    , note: String?
    , notes: List<Option<String>>
    , tags: Set<String>
    , byCode: Map<Code, Int>
    , byDay: Map<Date, Option<Decimal>>
    , byColour: Map<Colour, Int>
    , at: Time
    , stamped: DateTime
    , moment: Instant
    , flag: Bool
    , shape: Shape
    , colour: Colour
    }

behavior price : (wide: Wide, codes: List<Code>, byCode: Map<String, Int>) -> Int
let price (wide, codes, byCode) = List.length(codes)

behavior injected : (code: Code) -> Decimal
    ensures kept = value >= 0.0m || code == code

behavior pick : (n: Int) -> Colour | Missing | Int
    ensures Missing -> n > 0
let pick (n) = if n > 1 then Red else if n > 0 then Missing else n

behavior composed : (n: Int) -> List<Point>
let composed (n) = [Point { x = n }]

behavior counted = composed >-> sizes

behavior unoffered : (n: Int) -> Int
let unoffered (n) = n

behavior sizes : (points: List<Point>) -> Map<String, Set<Int>>
let sizes (points) = Map.empty
`;

/** What the compiler wrote of `EVERY_FORM`, as plain JSON to change one member of. */
async function written(): Promise<Record<string, any>> {
  const { bytes } = await compiled(EVERY_FORM);
  const [, held] = surfaceOf(await WebAssembly.compile(bytes));
  return JSON.parse(new TextDecoder().decode(held));
}

const encoded = (surface: unknown): Uint8Array => new TextEncoder().encode(JSON.stringify(surface));

/** The declaration called `name`, in `surface`. */
function declaration(surface: Record<string, any>, name: string): Record<string, any> {
  const found = surface.declarations.find((each: { name: string }) => each.name === name);
  assert.ok(found, `${name} is declared`);
  return found;
}

/** The field called `name` of the record called `record`, in `surface`. */
function fieldOf(surface: Record<string, any>, record: string, name: string): Record<string, any> {
  const found = declaration(surface, record).fields.find((each: { name: string }) => each.name === name);
  assert.ok(found, `${record} has ${name}`);
  return found;
}

/** The behavior called `name`, in `surface`. */
function behavior(surface: Record<string, any>, name: string): Record<string, any> {
  const found = surface.modules.flatMap((each: { behaviors: unknown[] }) => each.behaviors)
    .find((each: { name: string }) => each.name === name);
  assert.ok(found, `${name} is a behavior`);
  return found;
}

describe("a surface the compiler writes", () => {
  it("is read as it is written, every form of it, and frozen", async () => {
    const surface = await written();
    const read = readSurface(encoded(surface));
    assert.deepStrictEqual(JSON.parse(JSON.stringify(read)), surface);
    const forms = new Set(surface.declarations.map((each: { is: string }) => each.is));
    assert.deepEqual([...forms].sort(), ["newtype", "product", "sum", "unit"]);
    assert.ok(Object.isFrozen(read.declarations[0]));
    assert.ok(behavior(surface, "injected").reachOut !== undefined && behavior(surface, "unoffered").export === undefined);
  });
});

describe("a surface the compiler never writes", () => {
  /** A change made to what the compiler wrote, and what the refusal says of it. */
  const CHANGES: [string, (surface: Record<string, any>) => unknown, RegExp][] = [
    ["is not UTF-8", () => new Uint8Array([0x7b, 0xff, 0x7d]), /is not JSON/],
    ["writes a member twice", () => new TextEncoder().encode(`{"version":${SURFACE_VERSION},"version":${SURFACE_VERSION}}`),
      /is not JSON/],
    ["is another version", (s) => ({ ...s, version: SURFACE_VERSION + 1 }),
      new RegExp(`is version ${SURFACE_VERSION + 1}, and this glue reads version ${SURFACE_VERSION}$`)],
    ["says no version", (s) => ({ ...s, version: undefined }), /is of no version/],
    ["says its version as text", (s) => ({ ...s, version: String(SURFACE_VERSION) }), /is of no version/],
    ["holds a member nobody writes", (s) => ({ ...s, extra: 1 }), /not one a Souther compiler writes: .*extra/],
    ["leaves out what a declaration always has", (s) => { delete declaration(s, "Point").by; }, /by/],
    ["gives a member another type", (s) => { declaration(s, "Point").published = "yes"; }, /published/],
    ["spells a word another way", (s) => { declaration(s, "Point").by = "Module"; }, /by/],
    ["gives a field a member nobody writes", (s) => { declaration(s, "Point").fields[0].note = 1; }, /note/],
    ["writes a scalar nobody has", (s) => { declaration(s, "Point").fields[0].type.scalar = "float"; }, /scalar/],
    ["says an optional export is null", (s) => { behavior(s, "unoffered").export = null; }, /export/],
    ["declares a module twice", (s) => { s.modules.push(s.modules[0]); }, /the module every is there twice/],
    ["declares a type twice", (s) => { s.declarations.push(declaration(s, "Point")); }, /declares every\.Point twice/],
    ["gives a behavior twice", (s) => { s.modules[0].behaviors.push(behavior(s, "pick")); },
      /this surface has two behaviors called every\.pick/],
    ["names a behavior with a dot, which would be another module's", (s) => {
      // `every.a` publishing `b` and `every` publishing `a.b` would both be `every.a.b`.
      const kept = behavior(s, "unoffered");
      kept.name = "a.b";
      s.modules.push({ name: "every.a", behaviors: [{ ...kept, name: "b" }] });
    }, /"a\.b" of the module "every" is no name a model declares/],
    ["names a behavior with a $", (s) => { behavior(s, "unoffered").name = "un$offered"; },
      /"un\$offered" of the module "every" is no name a model declares/],
    ["gives a record two fields of one name", (s) => {
      const point = declaration(s, "Point");
      point.fields.push(point.fields[0]);
    }, /every\.Point has two fields called x/],
    ["names a type it declares nowhere", (s) => { declaration(s, "Line").fields[0].type.name = "Pointe"; },
      /every\.Pointe is named and declared nowhere/],
    ["exports a behavior under another name", (s) => { behavior(s, "pick").export = "every.pock"; },
      /every\.pick is exported as every\.pock/],
    ["publishes a behavior with no export", (s) => { delete behavior(s, "pick").export; }, /every\.pick is published, and has no export/],
    ["exports a behavior it keeps", (s) => { behavior(s, "unoffered").export = "every.unoffered"; },
      /every\.unoffered is not published, and has an export/],
    ["reaches out for what it writes itself", (s) => { behavior(s, "pick").reachOut = 1; },
      /every\.pick is implemented here, and is not reached out for/],
    ["supplies nothing for what the caller supplies", (s) => { delete behavior(s, "injected").reachOut; },
      /every\.injected is implemented injected, and is reached out for/],
    ["numbers a call out past those given out", (s) => { behavior(s, "injected").reachOut = 1; },
      /the reachOut numbers are 1, where they are each of 0 to 0 once/],
    ["numbers two declarations' decoding alike", (s) => {
      const numbered = s.declarations.filter((each: { decode?: number }) => each.decode !== undefined);
      assert.ok(numbered.length >= 2);
      numbered[1].decode = numbered[0].decode;
    }, /the decode numbers are/],
    ["says a type of the model's is not its own", (s) => { declaration(s, "Point").published = null; },
      /every\.Point is declared by module, and says nothing it is published/],
    ["tags two cases alike", (s) => { declaration(s, "Shape").cases.push(declaration(s, "Shape").cases[0]); },
      /every\.Shape has declared every\.Point as a case twice/],
    ["sends a record as an enumeration", (s) => { declaration(s, "Shape").form = { is: "enumeration" }; },
      /every\.Shape travels as an enumeration, and its case Point is no unit/],
    ["carries the tag and the contents under one key", (s) => {
      const form = declaration(s, "Shape").form;
      form.contents = form.tag;
    }, /every\.Shape carries its tag and its contents under one key/],
    ["carries the tag under a field's name", (s) => { declaration(s, "Shape").form.tag = "x"; },
      /every\.Shape carries its tag under x, which its case Point has a field called/],
    ["has a sum as a case of a sum", (s) => {
      declaration(s, "Shape").cases.push({ is: "declared", module: "every", name: "Colour" });
    }, /every\.Shape has the sum every\.Colour as a case/],
    ["answers a union of other cases than its members", (s) => {
      behavior(s, "pick").answers.crossing.cases.reverse();
    }, /every\.pick answers a union whose cases are .*, where its members descend to /],
    // What stands where is what the compiler writes there, and nothing it could write elsewhere.
    ["keys a map by a number", (s) => { fieldOf(s, "Wide", "byCode").type.key = { is: "scalar", scalar: "int" }; },
      /fields\/\d+\/type\/key\/scalar/],
    ["keys a map by a record", (s) => {
      fieldOf(s, "Wide", "byCode").type.key = { is: "declared", module: "every", name: "Point" };
    }, /every\.Wide\.byCode has a map keyed by every\.Point, which is neither an enumeration nor a newtype over a key/],
    ["keys a map by a sum that carries something", (s) => {
      fieldOf(s, "Wide", "byCode").type.key = { is: "declared", module: "every", name: "Shape" };
    }, /keyed by every\.Shape, which is neither/],
    ["keys a map by a newtype over a number", (s) => { declaration(s, "Code").wraps = { is: "scalar", scalar: "int" }; },
      /keyed by every\.Code, which is neither/],
    ["keys a map by a collection", (s) => {
      fieldOf(s, "Wide", "byCode").type.key = { is: "list", of: { is: "scalar", scalar: "string" } };
    }, /fields\/\d+\/type\/key\/is/],
    ["holds an optional of an optional", (s) => {
      const note = fieldOf(s, "Wide", "note");
      note.type = { is: "option", of: note.type };
    }, /fields\/\d+\/type\/of\/is/],
    ["gives a behavior an optional", (s) => {
      behavior(s, "price").parameters[0].type = { is: "option", of: { is: "scalar", scalar: "int" } };
    }, /parameters\/0\/type\/is/],
    ["gives a behavior a union", (s) => { behavior(s, "price").parameters[0].type = behavior(s, "pick").answers; },
      /parameters\/0\/type\/is/],
    ["answers an optional", (s) => { behavior(s, "pick").answers = { is: "option", of: { is: "scalar", scalar: "int" } }; },
      /answers\/is/],
    ["holds a union in a field", (s) => { fieldOf(s, "Wide", "flag").type = behavior(s, "pick").answers; },
      /fields\/\d+\/type\/is/],
    ["has a collection as a case", (s) => {
      declaration(s, "Shape").cases.push({ is: "list", of: { is: "scalar", scalar: "int" } });
    }, /cases\/\d+\/is/],
    ["has a newtype wrap itself", (s) => {
      declaration(s, "Code").wraps = { is: "declared", module: "every", name: "Code" };
    }, /every\.Code is a newtype that comes back to every\.Code, and wraps no value/],
  ];

  for (const [what, change, said] of CHANGES) {
    it(`is refused where it ${what}`, async () => {
      const surface = await written();
      const changed = change(surface);
      const bytes = changed instanceof Uint8Array ? changed : encoded(changed ?? surface);
      assert.throws(() => readSurface(bytes), said);
    });
  }
});
