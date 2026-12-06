// What a value of a type the surface names is, on either side of the boundary.
//
// The module reads and writes JSON, and JSON has one kind of number. The surface says which type
// each value is, so what crosses is read as the type says: an `Int` a `bigint` and a `Decimal` a
// Raoh `Decimal`, as Raoh's `long()` and `decimal()` give them, so nothing a model counts or prices
// is rounded or loses the places it was written to. Raoh writes a `bigint`, a `Decimal` and a
// JavaScript number as the numbers they are.
//
// A value a page holds is one of two kinds of JavaScript object, and never both. A record's names
// are the ones its type declares, so it is an object holding each of them as its own property; a
// map's keys are whatever the model put in it, so it is a `Map`, where no key is a member JavaScript
// gives every object. Nothing is `null` wherever a value is read, a field included: a module that
// leaves an optional field out wrote the same value as one that writes `null`, and a page reads one
// value.
//
// What a page hands over is written by its type as well, and not left to what Raoh makes of a
// JavaScript value: a type the binding declares is a TypeScript type, which a value meets by what it
// answers and not by what it is. A record's field is what reading it answers, a getter's included;
// a map is what iterating it answers, whatever class it is. So what a page hands over and what the
// module reads are one value.
//
// A form is the one place a page holds text where the model holds something else: every box is a
// string. So a value can also be read as a form gives it, text standing where a number or a yes or
// no is read as the JSON value it spells: what the text spells decides it, and nothing else. Text
// that spells no such value is left as it was typed, and the model says what is wrong with it, where
// it is, as it says of any other value. What an empty box means is not something the text says: an
// optional String holds the empty string as well as nothing, so that an empty box is nothing is a
// page's to choose, and not read off the type.

import { Decimal, JsonNumber, kindOf } from "@raoh/core";
import { type Declaration, declaredIn, type Form, keyOf, type Scalar, type Shape, type Surface, tagOf } from "./surface.ts";

/**
 * How a value of the surface's types is a JavaScript value, in what a module answers and in what a
 * page hands over: what a binding's types say and what this package reads and writes. A binding is
 * written for one of these, and a page holding a binding written for another would read values its
 * types do not describe, so the number is part of the fingerprint a binding is refused by. Any
 * change to what a type is written as, or to what a value is read or written as, takes the next one.
 */
export const REPRESENTATION = 2;

/** A JSON number, as RFC 8259 writes one: what text in a box must be to be read as a number. */
const NUMBER = /^-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?$/;

/** How what a page hands over is read, beyond what its type says. */
export interface Handed {
  /**
   * Whether it is a value of the binding's types, which is what its type reads of it and nothing
   * else: a record is its fields, whatever else the object holds. A value a decoder or a form reads
   * is typed by no one, and a member that is no field of its type is handed over, for the model to
   * refuse.
   */
  readonly typed: boolean;
  /** Whether text where the type has a number or a yes or no is read as what it spells, as a form gives it. */
  readonly fromText: boolean;
  /** Whether an empty string where the type has an optional value is read as nothing. */
  readonly emptyAsNothing: boolean;
}

/** A value of the types the binding declares, as a page hands it to a behavior or answers one. */
export const AS_HELD: Handed = { typed: true, fromText: false, emptyAsNothing: false };

/** A value a decoder reads, which nothing typed. */
export const AS_GIVEN: Handed = { typed: false, fromText: false, emptyAsNothing: false };

/** A form read as its text spells it, and as nothing else. */
export const AS_TYPED: Handed = { typed: false, fromText: true, emptyAsNothing: false };

/** The types a program's values are, by the declarations its surface names. */
export class Values {
  readonly #declared: ReadonlyMap<string, Declaration>;
  readonly #named = new WeakMap<object, Declaration>();

  constructor(surface: Surface) {
    this.#declared = declaredIn(surface);
  }

  /**
   * A value the module wrote, as Raoh's `parse` reads JSON, every object a `Map` and every number a
   * `JsonNumber`: as the value of `shape` a page holds, every record a plain object holding every
   * field its type declares, every map a `Map`, nothing `null`, an `Int` a `bigint` and a `Decimal`
   * a `Decimal` at the scale it was written to.
   *
   * @throws Error where what was written is not a value of `shape`, which a module never writes
   */
  read(shape: Shape, written: unknown): unknown {
    switch (shape.is) {
      case "scalar":
        return this.#scalar(shape.scalar, written);
      case "declared":
        return this.#readDeclared(this.#declaration(shape), written);
      case "list":
      case "set":
        return this.#elements(written).map((each) => this.read(shape.of, each));
      case "map":
        return new Map([...this.#members(written)].map(([name, each]) => [name, this.read(shape.value, each)]));
      case "option":
        return written === null ? null : this.read(shape.of, written);
      case "union":
        return this.#readAlternative(shape.crossing.cases, shape.crossing.form, written);
    }
  }

  /**
   * What a page hands over as a value of `shape`, as the module is to read it: each record as the
   * members its fields read as, each map as the entries iterating it gives, each list as its
   * elements, and nothing as `null`; and, as `handed` says, text as what it spells and an empty
   * string as nothing. Whatever is no value of `shape` is left as it was given, for the model to
   * say what is wrong with it.
   *
   * @throws TypeError for a map that iterates as something other than its entries, which would be
   *   written as some other value
   */
  given(shape: Shape, value: unknown, handed: Handed): unknown {
    switch (shape.is) {
      case "scalar":
        if (handed.fromText && typeof value === "string") {
          if ((shape.scalar === "int" || shape.scalar === "decimal") && NUMBER.test(value)) {
            return new JsonNumber(value);
          }
          if (shape.scalar === "bool" && (value === "true" || value === "false")) {
            return value === "true";
          }
        }
        return value;
      case "declared":
        return this.#givenDeclared(this.#declaration(shape), value, handed);
      case "list":
      case "set": {
        const elements = elementsOf(value);
        return elements === undefined ? value : elements.map((each) => this.given(shape.of, each, handed));
      }
      case "map":
        return mapOf(value, (each) => this.given(shape.value, each, handed)) ?? value;
      case "option":
        if (value === null || value === undefined || (handed.emptyAsNothing && value === "")) {
          return null;
        }
        return this.given(shape.of, value, handed);
      case "union":
        return this.#givenAlternative(shape.crossing.cases, shape.crossing.form, value, handed);
    }
  }

  #scalar(scalar: Scalar, written: unknown): unknown {
    switch (scalar) {
      case "int":
        if (written instanceof JsonNumber) {
          return BigInt(written.lexeme);
        }
        break;
      case "decimal":
        if (written instanceof JsonNumber) {
          return Decimal.parse(written.lexeme);
        }
        break;
      case "bool":
        if (typeof written === "boolean") {
          return written;
        }
        break;
      default:
        // A String and every temporal are written as text.
        if (typeof written === "string") {
          return written;
        }
    }
    throw new Error(`the module wrote ${describe(written)} where a ${scalar} is`);
  }

  /**
   * The declaration `shape` names. A shape is the surface's, read once, so what it names is kept
   * by the shape itself, and an element of a long list does not spell its type's name again.
   */
  #declaration(shape: { readonly module: string; readonly name: string }): Declaration {
    const found = this.#named.get(shape);
    if (found !== undefined) {
      return found;
    }
    const declaration = this.#declared.get(keyOf(shape));
    if (declaration === undefined) {
      throw new Error(`${keyOf(shape)} is a type this program's surface does not declare`);
    }
    this.#named.set(shape, declaration);
    return declaration;
  }

  #readDeclared(declaration: Declaration, written: unknown): unknown {
    switch (declaration.is) {
      case "product":
        return this.#readFields(declaration, written, {});
      case "newtype":
        return this.read(declaration.wraps, written);
      case "unit":
        this.#members(written);
        return {};
      case "sum":
        return this.#readAlternative(declaration.cases, declaration.form, written);
    }
  }

  /**
   * The fields of a product the module wrote, beside what `into` already holds: the tag of a case.
   * Every field the type declares is one of the object's own properties, whatever it is called. A
   * module leaves out only an optional field, which holds nothing: `null`.
   */
  #readFields(declaration: Declaration & { is: "product" }, written: unknown, into: Record<string, unknown>):
    Record<string, unknown> {
    const members = this.#members(written);
    for (const field of declaration.fields) {
      if (members.has(field.name)) {
        into[field.name] = this.read(field.type, members.get(field.name));
      } else if (field.type.is === "option") {
        into[field.name] = null;
      } else {
        throw new Error(`the module left out ${field.name}, which ${keyOf(declaration)} requires`);
      }
    }
    return into;
  }

  #readAlternative(cases: readonly Shape[], form: Form, written: unknown): unknown {
    if (form.is === "enumeration") {
      const chosen = cases.find((each) => tagOf(each) === written);
      if (chosen === undefined) {
        throw new Error(`the module wrote ${describe(written)}, which is none of its type's cases`);
      }
      return written;
    }
    const members = this.#members(written);
    const tag = members.get(form.tag);
    const chosen = cases.find((each) => tagOf(each) === tag);
    if (chosen === undefined) {
      throw new Error(`the module wrote a case tagged ${String(tag)}, which is none of its type's`);
    }
    const into: Record<string, unknown> = { [form.tag]: tag };
    if (chosen.is === "declared") {
      const declaration = this.#declaration(chosen);
      if (declaration.is === "unit") {
        return into;
      }
      if (declaration.is === "product") {
        return this.#readFields(declaration, written, into);
      }
    }
    // A newtype or a primitive is what it is written as, under a member of its own beside the tag.
    into[form.contents] = this.read(chosen, members.get(form.contents));
    return into;
  }

  #givenDeclared(declaration: Declaration, value: unknown, handed: Handed): unknown {
    switch (declaration.is) {
      case "product":
        return isObject(value) ? this.#givenFields(declaration, value, handed, new Map()) : value;
      case "newtype":
        return this.given(declaration.wraps, value, handed);
      case "unit":
        return value;
      case "sum":
        return this.#givenAlternative(declaration.cases, declaration.form, value, handed);
    }
  }

  /**
   * A product a page hands over, beside what `into` already holds: each field as what reading it
   * answers, read as the field's type, and, where it is typed by no one, any other member of its
   * own left as it is, for the model to refuse. A field that reads as nothing is left out, which the
   * module reads as it reads one that is not there.
   */
  #givenFields(declaration: Declaration & { is: "product" }, value: object, handed: Handed,
    into: Map<string, unknown>): Map<string, unknown> {
    this.#untyped(value, handed, into);
    for (const field of declaration.fields) {
      const each = fieldOf(value, field.name);
      if (each === undefined) {
        into.delete(field.name);
      } else {
        into.set(field.name, this.given(field.type, each, handed));
      }
    }
    return into;
  }

  #givenAlternative(cases: readonly Shape[], form: Form, value: unknown, handed: Handed): unknown {
    if (form.is === "enumeration" || !isObject(value)) {
      return value;
    }
    const tag = fieldOf(value, form.tag);
    const chosen = cases.find((each) => tagOf(each) === tag);
    if (chosen === undefined) {
      return value;
    }
    const into = new Map<string, unknown>([[form.tag, tag]]);
    if (chosen.is === "declared") {
      const declaration = this.#declaration(chosen);
      if (declaration.is === "product") {
        return this.#givenFields(declaration, value, handed, into);
      }
      if (declaration.is === "unit") {
        return into;
      }
    }
    this.#untyped(value, handed, into);
    const contents = fieldOf(value, form.contents);
    if (contents !== undefined) {
      into.set(form.contents, this.given(chosen, contents, handed));
    }
    return into;
  }

  /** Into `into`, beside what it holds, the members of `value`'s own where nothing typed it. */
  #untyped(value: object, handed: Handed, into: Map<string, unknown>): void {
    if (handed.typed) {
      return;
    }
    for (const [name, each] of ownMembersOf(value)) {
      if (!into.has(name)) {
        into.set(name, each);
      }
    }
  }

  #members(written: unknown): Map<string, unknown> {
    if (!(written instanceof Map)) {
      throw new Error(`the module wrote ${describe(written)} where its type has an object`);
    }
    return written as Map<string, unknown>;
  }

  #elements(written: unknown): unknown[] {
    if (!Array.isArray(written)) {
      throw new Error(`the module wrote ${describe(written)} where its type has an array`);
    }
    return written;
  }
}

/** What a value the module wrote is, said where it is not what its type has. */
function describe(written: unknown): string {
  return written instanceof Map ? "an object" : Array.isArray(written) ? "an array"
    : written instanceof JsonNumber ? `the number ${written.lexeme}` : JSON.stringify(written) ?? String(written);
}

/**
 * Whether `value` is an object as Raoh reads one and writes it to the module: a `Map` of string
 * keys, or an object whose data are its own properties. Anything Raoh has no place for, which it
 * refuses when it writes the value, is left for that refusal.
 */
function isObject(value: unknown): value is object {
  if (typeof value !== "object" || value === null) {
    return false;
  }
  try {
    return kindOf(value) === "object";
  } catch {
    return false;
  }
}

/** An object's members as Raoh writes them to the module: a `Map`'s entries, or its own properties. */
function ownMembersOf(value: object): [string, unknown][] {
  return value instanceof Map ? [...(value as Map<string, unknown>)] : Object.entries(value);
}

/**
 * What reading `name` of `value` answers, as a value of a type declaring it answers it: a `Map`'s
 * entry, a property of the object's own, or a getter of a class it is an instance of. What a class
 * holds otherwise is a method, or the class itself under `constructor`, and what every object has
 * under the name is no field of the value's: each reads as nothing.
 */
function fieldOf(value: object, name: string): unknown {
  if (value instanceof Map) {
    return (value as Map<string, unknown>).get(name);
  }
  if (Object.hasOwn(value, name)) {
    return (value as Record<string, unknown>)[name];
  }
  for (let at = Object.getPrototypeOf(value) as object | null; at !== null && at !== Object.prototype;
    at = Object.getPrototypeOf(at)) {
    const held = Object.getOwnPropertyDescriptor(at, name);
    if (held !== undefined) {
      return held.get === undefined ? undefined : (value as Record<string, unknown>)[name];
    }
  }
  return undefined;
}

/** The elements of a list a page hands over: an array's, or what iterating it gives. */
function elementsOf(value: unknown): unknown[] | undefined {
  if (Array.isArray(value)) {
    return value;
  }
  return iterable(value) ? Array.from(value) : undefined;
}

/**
 * A map a page hands over, each value as `given` writes it: its entries are what iterating it
 * gives, as a `ReadonlyMap` answers them whatever class it is; or, of an object that is not
 * iterable, its own members, as a form gives a map. Nothing, where it is neither.
 *
 * @throws TypeError where iterating it gives something other than entries
 */
function mapOf(value: unknown, given: (each: unknown) => unknown): Map<unknown, unknown> | undefined {
  const map = new Map<unknown, unknown>();
  if (iterable(value)) {
    for (const entry of value) {
      if (!Array.isArray(entry) || entry.length !== 2) {
        throw new TypeError(`a map is handed over as what iterating it gives, its entries, and this gave ${String(entry)}`);
      }
      map.set(entry[0], given(entry[1]));
    }
    return map;
  }
  if (!isObject(value)) {
    return undefined;
  }
  for (const [key, each] of ownMembersOf(value)) {
    map.set(key, given(each));
  }
  return map;
}

/** Whether `value` is an object a page iterates, and no text. */
function iterable(value: unknown): value is Iterable<unknown> {
  return typeof value === "object" && value !== null
    && typeof (value as { [Symbol.iterator]?: unknown })[Symbol.iterator] === "function";
}
