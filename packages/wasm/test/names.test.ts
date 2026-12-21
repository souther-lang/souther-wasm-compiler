// What the binding calls what the model names, held to the properties names.ts says it has. None of
// these starts a compiler: a name is a function of the one thing it names, so it is read over every
// code point and over every short name made of what is awkward about names.

import assert from "node:assert/strict";
import { describe, it } from "node:test";
import ts from "typescript";
import { bindingFor } from "../src/generate.ts";
import { identifier, parameterNames, RESERVED, typeName } from "../src/names.ts";
import { keyOf, readSurface, type Surface, type SurfaceDocument } from "../src/surface.ts";
import { REPRESENTATION, Values } from "../src/values.ts";

/** What a binding written here says it was generated from, which none of these tests loads. */
const CONTRACT = { surface: "0".repeat(64), representation: REPRESENTATION } as const;

const TARGET = ts.ScriptTarget.ES2020;

/** Whether `name` is one identifier to TypeScript's own scanner, which is not this package's table. */
function reads(name: string): boolean {
  const points = Array.from(name, (each) => each.codePointAt(0)!);
  return points.length > 0 && ts.isIdentifierStart(points[0]!, TARGET)
    && points.every((each) => ts.isIdentifierPart(each, TARGET));
}

/** What a name is, read back from the identifier written for it, by the grammar identifier says. */
function read(written: string): string {
  if (!written.startsWith("_")) {
    return written;
  }
  let name = "";
  for (let i = 1; i < written.length;) {
    if (written[i] === "_" && written[i + 1] === "_") {
      name += "_";
      i += 2;
    } else if (written[i] === "_" && written[i + 1] === "u") {
      const end = written.indexOf("_", i + 2);
      assert.ok(end > i + 2, `${written}: a code point that does not end`);
      name += String.fromCodePoint(parseInt(written.slice(i + 2, end), 16));
      i = end + 1;
    } else {
      assert.notEqual(written[i], "_", `${written}: a _ that is neither doubled nor beginning a code point`);
      const each = String.fromCodePoint(written.codePointAt(i)!);
      name += each;
      i += each.length;
    }
  }
  return name;
}

/** Whether `name` is one a binding writes as it is, by TypeScript's own scanner. */
const plain = (name: string): boolean => name[0] !== "_" && reads(name);

describe("an identifier", () => {
  it("is one TypeScript reads and can be read back, for a code point of each kind", () => {
    // What is written turns on a code point only by whether TypeScript reads it at the start of an
    // identifier, inside one or not at all, which identifier.test.ts holds the table to for every
    // code point, and by how many digits it is written in where it is not read: one of each.
    const kinds: [number, string][] = [
      [0x61, "a"], [0x24, "$"], [0x4fdd, "保"], [0x10428, "\u{10428}"],
      [0x30, "_0"], [0x5f, "___"],
      [0x0, "__u0000_"], [0x2d, "__u002d_"], [0x88f, "__u088f_"], [0xffff, "__uffff_"],
      [0x1f600, "__u1f600_"], [0x10ffff, "__u10ffff_"],
    ];
    for (const [cp, expected] of kinds) {
      const name = String.fromCodePoint(cp);
      const written = identifier(name);
      assert.equal(written, expected, `U+${cp.toString(16)}`);
      assert.ok(reads(written), `U+${cp.toString(16)} is written ${written}`);
      assert.equal(read(written), name, `U+${cp.toString(16)} is written ${written}`);
      assert.equal(plain(name), written === name, `U+${cp.toString(16)}`);
    }
  });

  it("is one TypeScript reads, one name's and no other's, for every short name over what is awkward", () => {
    // `_` and `u` and the digits of a code point are what an escape is made of, `1` and `-` what an
    // identifier does not begin with or hold, U+088F what Souther admits and TypeScript does not,
    // and the rest what is kept: a name of any of these is the kind a model can make. What is
    // written for a character turns on it and on the one before it, so three in a row hold every
    // way two of them meet with something on either side.
    const alphabet = ["_", "u", "0", "f", "a", "-", "࢏", "保", "\u{10428}"];
    const written = new Map<string, string>();
    let names = [""];
    for (let length = 0; length <= 3; length++) {
      for (const name of names) {
        const identifierOf = identifier(name);
        assert.ok(reads(identifierOf), `${JSON.stringify(name)} is written ${identifierOf}`);
        assert.equal(read(identifierOf), name, `${JSON.stringify(name)} is written ${identifierOf}`);
        assert.equal(written.get(identifierOf), undefined,
          `${JSON.stringify(name)} and ${JSON.stringify(written.get(identifierOf))} are both written ${identifierOf}`);
        written.set(identifierOf, name);
        if (plain(name)) {
          assert.equal(identifierOf, name);
        }
      }
      names = names.flatMap((name) => alphabet.map((each) => name + each));
    }
    assert.equal(written.size, 1 + 9 + 81 + 729);
  });

  it("does not write a name TypeScript refuses as another that it reads", () => {
    // Both are names Souther admits, and the second is what the first came to before this was one name each.
    assert.notEqual(identifier("a࢏"), identifier("a_u088f_"));
    assert.equal(identifier("a_u088f_"), "a_u088f_");
    assert.equal(identifier("a࢏"), "_a_u088f_");
    assert.equal(identifier("a_࢏"), "_a___u088f_");
  });

  it("keeps a name in the script it is written in", () => {
    for (const name of ["保険者番号", "位置", "αβ", "\u{10428}型", "Éa"]) {
      assert.equal(identifier(name), name);
    }
  });
});

describe("what a signature calls its parameters", () => {
  it("is each one's own name, marked where TypeScript reserves it, and its place where it has none", () => {
    assert.deepEqual(parameterNames(["位置", null, "argument1", "class", "a࢏"]),
      ["位置", "$1", "argument1", "class$", "_a_u088f_"]);
  });
});

describe("what a type is called", () => {
  const DECLARED = [
    { module: "a", name: "X" },
    { module: "b", name: "X" },
    { module: "a.b", name: "C" },
    { module: "a", name: "BC" },
    { module: "a", name: "bC" },
    { module: "a", name: "class" },
    { module: "a", name: "Bound" },
    { module: "p", name: "a࢏" },
    { module: "p", name: "a_u088f_" },
  ];

  it("is its module and its name, whatever else is declared", () => {
    assert.deepEqual(DECLARED.map(typeName), [
      "a$X", "b$X", "a$b$C", "a$BC", "a$bC", "a$class", "a$Bound", "_p$a_u088f_", "p$a_u088f_",
    ]);
  });

  it("is one identifier TypeScript reads, another for each type, and none a binding declares or TypeScript reserves", () => {
    const names = DECLARED.map(typeName);
    assert.equal(new Set(names).size, DECLARED.length);
    for (const name of names) {
      assert.ok(reads(name), name);
      assert.ok(name.includes("$"), name);
    }
    for (const reserved of [...RESERVED, "souther", "CONTRACT", "Supplied", "Bound", "load", "string", "never"]) {
      assert.ok(!reserved.includes("$"), reserved);
    }
  });
});

describe("the names made with $", () => {
  // What bears on where a module ends and a name begins, short of a `$`: a letter in each case,
  // what puts a name under an escape, and what TypeScript reserves. How one name is escaped is
  // held above.
  const PARTS = ["a", "B", "_", "࢏", "class"];
  const NAMES = PARTS.flatMap((first) => [first, ...PARTS.slice(0, 3).map((second) => first + second)]);

  it("are one type's each, for every module of one or two parts and every name over what is awkward", () => {
    const modules = [...PARTS, ...PARTS.flatMap((outer) => PARTS.map((inner) => `${outer}.${inner}`))];
    const written = new Map<string, string>();
    for (const module of modules) {
      for (const name of NAMES) {
        const called = typeName({ module, name });
        assert.ok(reads(called), `${module} ${name} is written ${called}`);
        assert.ok(called.includes("$"), called);
        assert.equal(written.get(called), undefined,
          `${module} ${name} and ${written.get(called)} are both written ${called}`);
        written.set(called, `${module} ${name}`);
      }
    }
    assert.equal(written.size, modules.length * NAMES.length);
  });

  it("are one parameter's each, for every two parameters that are not one name", () => {
    const given = [null, ...NAMES, "eval", "await"];
    for (const first of given) {
      for (const second of given) {
        if (first !== null && first === second) {
          continue;
        }
        const [one, other] = parameterNames([first, second]);
        assert.notEqual(one, other, `${first} and ${second}`);
        for (const each of [one!, other!]) {
          assert.ok(reads(each), each);
          assert.ok(!RESERVED.has(each), each);
        }
      }
    }
  });

  it("are refused what no model writes and would be another's key or identifier", () => {
    // `a.b` declaring `C` is the key of `a` declaring `b.C`, and the identifier of `a$b` declaring `C`.
    assert.throws(() => keyOf({ module: "a", name: "b.C" }), /no name a model declares/);
    assert.throws(() => typeName({ module: "a$b", name: "C" }), /no name a model declares/);
    assert.throws(() => typeName({ module: "a", name: "b$C" }), /no name a model declares/);
    assert.throws(() => parameterNames(["class", "class$"]), /no parameter of a model/);
    assert.throws(() => parameterNames([null, "$0"]), /no parameter of a model/);
    assert.throws(() => parameterNames(["a", null, "a"]), /no parameter of a model/);
    assert.deepEqual(parameterNames([null, null]), ["$0", "$1"]);
  });

  // A surface declaring one type twice is refused where it is read; what is not read is not taken
  // at its word, for a binding and for the values alike, whatever it looks like.
  it("are refused a surface readSurface did not read, for a binding and for the values alike", () => {
    const twice = {
      version: 5,
      modules: [],
      declarations: [
        { module: "m", name: "X", by: "module", published: true, is: "unit" },
        { module: "m", name: "X", by: "module", published: true, is: "unit" },
      ],
    } satisfies SurfaceDocument;
    assert.throws(() => readSurface(new TextEncoder().encode(JSON.stringify(twice))), /declares m\.X twice/);
    const forged = twice as unknown as Surface;
    assert.throws(() => bindingFor(forged, CONTRACT), /one readSurface read/);
    assert.throws(() => new Values(forged), /one readSurface read/);
  });
});

describe("a binding", () => {
  it("does not let a name in the module it is generated from end the comment it is named in", () => {
    // A module is read as it is, and one written by hand can name a declaration whatever it likes.
    const surface = readSurface(new TextEncoder().encode(JSON.stringify({
      version: 5,
      modules: [],
      declarations: [{ module: "m", name: "X */ export const injected = 1; /*", by: "module", published: true, is: "unit" }],
    } satisfies SurfaceDocument)));
    const source = ts.createSourceFile("binding.ts", bindingFor(surface, CONTRACT), TARGET, true);
    const declared = source.statements.flatMap((each) => ts.isVariableStatement(each)
      ? each.declarationList.declarations.map((it) => it.name.getText(source)) : []);
    assert.deepEqual(declared, ["CONTRACT"]);
  });
});
