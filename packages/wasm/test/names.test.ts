// What the binding calls what the model names, held to the properties names.ts says it has. None of
// these starts a compiler: a name is a function of the one thing it names, so it is read over every
// code point and over every short name made of what is awkward about names.

import assert from "node:assert/strict";
import { describe, it } from "node:test";
import ts from "typescript";
import { bindingFor } from "../src/generate.ts";
import { identifier, parameterNames, RESERVED, typeName } from "../src/names.ts";
import type { Surface } from "../src/surface.ts";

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
  it("is one TypeScript reads and can be read back, for every code point", () => {
    for (let cp = 0; cp <= 0x10ffff; cp++) {
      const name = String.fromCodePoint(cp);
      const written = identifier(name);
      assert.ok(reads(written), `U+${cp.toString(16)} is written ${written}`);
      assert.equal(read(written), name, `U+${cp.toString(16)} is written ${written}`);
      if (plain(name)) {
        assert.equal(written, name);
      }
    }
  });

  it("is one TypeScript reads, one name's and no other's, for every short name over what is awkward", () => {
    // `_` and `u` and the digits of a code point are what an escape is made of, `1` and `-` what an
    // identifier does not begin with or hold, U+088F what Souther admits and TypeScript does not,
    // and the rest what is kept: a name of any of these is the kind a model can make.
    const alphabet = ["_", "u", "0", "f", "a", "1", "-", " ", "$", "࢏", "౜", "保", "\u{10428}"];
    const written = new Map<string, string>();
    let names = [""];
    for (let length = 0; length <= 4; length++) {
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
    assert.ok(written.size > 20000);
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
    for (const reserved of [...RESERVED, "souther", "FINGERPRINT", "Supplied", "Bound", "load", "string", "never"]) {
      assert.ok(!reserved.includes("$"), reserved);
    }
  });
});

describe("the names made with $", () => {
  // What is awkward about a name short of a `$`: what an escape is made of, what TypeScript does
  // not read, what it reserves, and a letter in each case.
  const PARTS = ["a", "B", "_", "u", "0", "࢏", "class", "a_u088f_"];
  const NAMES = PARTS.flatMap((first) => [first, ...PARTS.slice(0, 5).map((second) => first + second)]);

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

  it("are refused a name that holds one, which is no model's and would be another's identifier", () => {
    assert.throws(() => typeName({ module: "a$b", name: "C" }), /holds a \$/);
    assert.throws(() => typeName({ module: "a", name: "b$C" }), /holds a \$/);
    assert.throws(() => parameterNames(["class", "class$"]), /holds a \$/);
    assert.throws(() => parameterNames([null, "$0"]), /holds a \$/);
  });

  it("are refused one name given to two parameters", () => {
    assert.throws(() => parameterNames(["a", null, "a"]), /both named "a"/);
    assert.deepEqual(parameterNames([null, null]), ["$0", "$1"]);
  });
});

describe("a binding", () => {
  it("does not let a name in the module it is generated from end the comment it is named in", () => {
    // A module is read as it is, and one written by hand can name a declaration whatever it likes.
    const surface = {
      version: 5,
      modules: [],
      declarations: [{ module: "m", name: "X */ export const injected = 1; /*", by: "module", published: true, is: "unit" }],
    } satisfies Surface;
    const source = ts.createSourceFile("binding.ts", bindingFor(surface, "fingerprint"), TARGET, true);
    const declared = source.statements.flatMap((each) => ts.isVariableStatement(each)
      ? each.declarationList.declarations.map((it) => it.name.getText(source)) : []);
    assert.deepEqual(declared, ["FINGERPRINT"]);
  });
});
