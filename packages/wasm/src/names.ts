// What the binding calls what the model names: the TypeScript identifiers it declares.
//
// A name here is a function of the one thing it names and nothing else: not of what else the model
// declares, nor of the order the declarations came in, nor of the Node that runs this. So what a
// page imports from a binding is what the model says, and a binding generated again from a module
// that changed in one place changes in that place. No model writes `$` in a name, nor begins one
// with `_`, and TypeScript reads both; so whatever is made here is spelled with one of them, and is
// a name no declaration of a model comes to. The properties are these, and test/names.test.ts holds
// each of them:
//
//   valid      an identifier is one TypeScript reads, in a binding read by the TypeScript the README names
//   injective  two things are never written as one identifier
//   alone      what a thing is called does not change with what else is declared
//   apart      no name of the model's is one the binding declares itself, or TypeScript reserves

import { isIdentifierPart, isIdentifierStart } from "./ts-identifier-table.ts";

/**
 * What TypeScript does not take as the name of a parameter: what JavaScript reserves in strict code
 * and in a module. A type's name is never one of these, since it holds a `$`.
 */
export const RESERVED: ReadonlySet<string> = new Set([
  "break", "case", "catch", "class", "const", "continue", "debugger", "default", "delete", "do",
  "else", "enum", "export", "extends", "false", "finally", "for", "function", "if", "import", "in",
  "instanceof", "new", "null", "return", "super", "switch", "this", "throw", "true", "try",
  "typeof", "var", "void", "while", "with", "implements", "interface", "let", "package",
  "private", "protected", "public", "static", "yield", "await", "arguments", "eval",
]);

/**
 * `name` as an identifier TypeScript reads.
 *
 * A name every character of which TypeScript reads in an identifier, and the first as its start,
 * and which does not begin with `_`, is written as it is. Any other is written under a `_` of its
 * own, which no name written as it is begins with, so the two kinds cannot meet: a `_` in it is
 * written `__`, and a character TypeScript does not read there is written as its code point between
 * `_u` and `_`, as `_u088f_`. Read from the left, `__` is a `_` and `_u` is the beginning of a code
 * point, since a `_` of the name is never followed by `u` without being doubled first; so there is
 * one name to read back from what is written, which is what makes two names two identifiers.
 *
 * What TypeScript reads as an identifier is its own table (ts-identifier-table.ts), which is neither
 * Node's nor that of the language the model is written in, so a name that language admits may hold a
 * character TypeScript does not read.
 */
export function identifier(name: string): string {
  const characters = Array.from(name);
  const plain = characters.length > 0 && characters[0] !== "_"
    && isIdentifierStart(characters[0]!.codePointAt(0)!)
    && characters.every((each) => isIdentifierPart(each.codePointAt(0)!));
  if (plain) {
    return name;
  }
  return "_" + characters.map((each) => {
    const codePoint = each.codePointAt(0)!;
    if (each === "_") {
      return "__";
    }
    return isIdentifierPart(codePoint) ? each : `_u${codePoint.toString(16).padStart(4, "0")}_`;
  }).join("");
}

/**
 * `name`, which is to be one a model wrote, or an error where it holds a `$`.
 *
 * The names below are made with `$`, and are one thing's each because no name they are made from
 * holds one. A surface a Souther compiler wrote holds none; one written by hand may, and
 * `a.b` beside `a$b`, or `class` beside `class$`, would then be one identifier. So the names are
 * made for what a model can write and refuse the rest, where they are made, whoever handed the
 * surface over.
 */
function ofAModel(name: string, what: string): string {
  if (name.includes("$")) {
    throw new Error(`${what} ${JSON.stringify(name)} holds a $, which no name of a model does: `
      + "a binding is written from the surface a Souther compiler put in a module");
  }
  return name;
}

/** A declaration, as far as what it is called goes. */
export interface Named {
  readonly module: string;
  readonly name: string;
}

/**
 * What the binding calls a type the model declares: its module and its name, with `$` where the
 * model writes `.` and between the two, as `shop$order$Line`. A type is its module and its name, so
 * this is the type and no other; and it holds a `$`, so it is nothing the binding declares itself
 * and nothing TypeScript reserves.
 */
export function typeName(declared: Named): string {
  const module = ofAModel(declared.module, "the module");
  return identifier(`${module.replaceAll(".", "$")}$${ofAModel(declared.name, "the type")}`);
}

/**
 * What a signature calls its parameters, in order: the name the model gave each, with a `$` after
 * one TypeScript reserves, and `$0`, `$1`… by its place where the model gave none. Two parameters
 * are one identifier only where they were given one name, which no signature of a model does and
 * is refused.
 */
export function parameterNames(declared: readonly (string | null)[]): string[] {
  const names = declared.map((each, at) => {
    if (each === null) {
      return `$${at}`;
    }
    const name = ofAModel(each, "the parameter");
    return RESERVED.has(name) ? `${name}$` : identifier(name);
  });
  const twice = declared.find((each, at) => each !== null && declared.indexOf(each) !== at);
  if (twice !== undefined) {
    throw new Error(`two parameters of one signature are both named ${JSON.stringify(twice)}, `
      + "which no signature of a model is");
  }
  return names;
}
