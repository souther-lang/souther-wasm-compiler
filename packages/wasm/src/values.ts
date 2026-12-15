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
// gives every object. Nothing is `null` wherever a value is read, a field included: a module leaves
// an optional field out where it holds nothing, and a page reads that as `null`.
//
// What a page hands over is one of two things, and what may be done to it on its way to the module
// is decided by which, never by where in a value it stands. A value of the binding's types, which a
// typed behavior is called with or a supplied function of a binding answers, already meets its type,
// and is written by it: a type the binding declares is a TypeScript type, which a value meets by
// what it answers and not by what it is, so a record's field is what reading it answers, a getter's
// included, and a map is what iterating it answers, whatever class it is. A value nothing typed — a
// decoder's input, a form's, an argument of the untyped call — is what the model is to judge, and is
// handed over as Raoh reads it: no member left out, none added, and no array, object or any other
// kind made into another, since what was handed over is the only evidence of what is wrong with it.
//
// A form is the one place a page holds text where the model holds something else: every box is a
// string. So a form's value is read with text standing where a number or a yes or no is read as the
// JSON value it spells: what the text spells decides it, and nothing else, and it is the one thing
// done to a value nothing typed. Text that spells no such value is left as it was typed, and the
// model says what is wrong with it, where it is, as it says of any other value. What an empty box
// means is not something the text says: an optional String holds the empty string as well as
// nothing, so that an empty box is nothing is a page's to choose, and not read off the type.

import { Decimal, Instant, JsonNumber, kindOf, LocalDate, LocalDateTime, LocalTime } from "@raoh/core";
import { ProtocolViolation } from "./protocol.ts";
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

/** An `Int` as the module writes one: its digits, a minus where it is below nought. */
const INTEGER = /^-?(?:0|[1-9][0-9]*)$/;

/** The least and the greatest `Int`, which is signed 64-bit. */
const INT_RANGE = { least: -(2n ** 63n), greatest: 2n ** 63n - 1n } as const;

/** Each scalar as a model calls it, after the article it is said with. */
const SCALAR_NAMES: Readonly<Record<Scalar, string>> = {
  string: "a String", int: "an Int", bool: "a Bool", decimal: "a Decimal",
  date: "a Date", time: "a Time", datetime: "a DateTime", instant: "an Instant",
};

/** Whether text is a temporal of each kind as the module writes one, by what Raoh reads as it. */
const TEMPORAL: Readonly<Record<"date" | "time" | "datetime" | "instant", (text: string) => boolean>> = {
  date: (text) => LocalDate.parse(text) !== undefined,
  time: (text) => LocalTime.parse(text) !== undefined,
  datetime: (text) => LocalDateTime.parse(text) !== undefined,
  instant: (text) => Instant.parse(text) !== undefined,
};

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
   * Read as the module writes a value of `shape` and nothing else: no member its type does not
   * declare, no number that is not of its type's kind and range, no temporal that is not one, and
   * an optional field either left out or holding what it holds, never `null` for nothing.
   *
   * @throws ProtocolViolation where what was written is not a value of `shape`, which a module never
   *   writes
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
        return new Map([...this.#members(written)].map(([name, each]) => {
          this.#key(shape.key, name);
          return [name, this.read(shape.value, each)];
        }));
      case "option":
        return written === null ? null : this.read(shape.of, written);
      case "union":
        return this.#readAlternative(shape.crossing.cases, shape.crossing.form, written);
    }
  }

  /**
   * Refuses a map's key the module could not have written for a key of `shape`: what it spells a
   * key as is its text, a temporal as it writes one, and a case of an enumeration as its name.
   */
  #key(shape: Shape, name: string): void {
    if (shape.is === "scalar") {
      if (shape.scalar === "string" || (shape.scalar in TEMPORAL && TEMPORAL[shape.scalar as keyof typeof TEMPORAL](name))) {
        return;
      }
    } else if (shape.is === "declared") {
      const declaration = this.#declaration(shape);
      if (declaration.is === "newtype") {
        this.#key(declaration.wraps, name);
        return;
      }
      if (declaration.is === "sum" && declaration.form.is === "enumeration"
        && declaration.cases.some((each) => tagOf(each) === name)) {
        return;
      }
    }
    throw new ProtocolViolation(`the module wrote the key ${JSON.stringify(name)} in a map keyed by `
      + (shape.is === "declared" ? keyOf(shape) : shape.is === "scalar" ? SCALAR_NAMES[shape.scalar] : shape.is));
  }

  /**
   * A value of the binding's types, as the module is to read it: what its type reads of it, as
   * TypeScript reads a value of it. A record is the fields its type declares, each what reading it
   * answers, a getter's included, and nothing else the object holds; a unit holds nothing; a case
   * of a sum is its tag and what the case holds; a map is the entries iterating it gives, whatever
   * class implements `ReadonlyMap`; a list or a set is the elements iterating it gives; nothing is
   * `null`. Each member is read once. What its type does not describe, which only a cast hands
   * over, is left as it is, for the model to refuse.
   *
   * @throws TypeError for a map that iterates as something other than its entries, which no
   *   `ReadonlyMap` does
   */
  written(shape: Shape, value: unknown): unknown {
    switch (shape.is) {
      case "scalar":
        return value;
      case "declared":
        return this.#writtenDeclared(this.#declaration(shape), value);
      case "list":
      case "set":
        // An array's hole is a place no element is at, which no type describes: it is left a hole,
        // which Raoh refuses, and not made an element of nothing.
        return Array.isArray(value) ? value.map((each) => this.written(shape.of, each))
          : iterable(value) ? Array.from(value, (each) => this.written(shape.of, each)) : value;
      case "map":
        return iterable(value) ? entriesWritten(value, (each) => this.written(shape.value, each)) : value;
      case "option":
        return value === null || value === undefined ? null : this.written(shape.of, value);
      case "union":
        return this.#writtenAlternative(shape.crossing.cases, shape.crossing.form, value);
    }
  }

  /**
   * A form's value, which nothing typed, as the module is to judge it: as Raoh reads it, with text
   * where `shape` has a number or a yes or no read as what it spells, and, where `emptyAsNothing`,
   * an empty string where `shape` has an optional value read as nothing. That is all that is done
   * to it: every member an object holds is kept, whether or not its type declares it, and no array,
   * object or other kind is made into another, wherever in the value it stands. Each member is read
   * once.
   */
  formed(shape: Shape, value: unknown, emptyAsNothing: boolean): unknown {
    switch (shape.is) {
      case "scalar":
        if (typeof value === "string") {
          if ((shape.scalar === "int" || shape.scalar === "decimal") && NUMBER.test(value)) {
            return new JsonNumber(value);
          }
          if (shape.scalar === "bool" && (value === "true" || value === "false")) {
            return value === "true";
          }
        }
        return value;
      case "declared":
        return this.#formedDeclared(this.#declaration(shape), value, emptyAsNothing);
      case "list":
      case "set":
        // An element that is a getter is code and not an element, which Raoh refuses: the array is
        // left as it is for that, and none of its elements is read.
        return Array.isArray(value) && !holdsAGetter(value)
          ? value.map((each) => this.formed(shape.of, each, emptyAsNothing)) : value;
      case "map":
        return this.#formedObject(value, emptyAsNothing, () => () => shape.value);
      case "option":
        return (emptyAsNothing && value === "") ? null
          : value === null || value === undefined ? value : this.formed(shape.of, value, emptyAsNothing);
      case "union":
        return this.#formedAlternative(shape.crossing.cases, shape.crossing.form, value, emptyAsNothing);
    }
  }

  #scalar(scalar: Scalar, written: unknown): unknown {
    switch (scalar) {
      case "int":
        if (written instanceof JsonNumber && INTEGER.test(written.lexeme)) {
          const value = BigInt(written.lexeme);
          if (value >= INT_RANGE.least && value <= INT_RANGE.greatest) {
            return value;
          }
        }
        break;
      case "decimal":
        if (written instanceof JsonNumber) {
          const value = Decimal.parse(written.lexeme);
          if (value !== undefined) {
            return value;
          }
        }
        break;
      case "bool":
        if (typeof written === "boolean") {
          return written;
        }
        break;
      case "string":
        if (typeof written === "string") {
          return written;
        }
        break;
      default:
        // Every temporal is written as text, which is kept as it was written.
        if (typeof written === "string" && TEMPORAL[scalar](written)) {
          return written;
        }
    }
    throw new ProtocolViolation(`the module wrote ${describe(written)} where ${SCALAR_NAMES[scalar]} is`);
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
      // The surface was read, and a name it does not declare is refused there; this is a shape
      // from somewhere else.
      throw new Error(`${keyOf(shape)} is a type this program's surface does not declare`);
    }
    this.#named.set(shape, declaration);
    return declaration;
  }

  #readDeclared(declaration: Declaration, written: unknown): unknown {
    switch (declaration.is) {
      case "product":
        return this.#readFields(declaration, this.#members(written), {}, []);
      case "newtype":
        return this.read(declaration.wraps, written);
      case "unit":
        this.#only(keyOf(declaration), this.#members(written), []);
        return {};
      case "sum":
        return this.#readAlternative(declaration.cases, declaration.form, written);
    }
  }

  /**
   * The fields of a product the module wrote, beside what `into` already holds: the tag of a case,
   * which `beside` names. Every field the type declares is one of the object's own properties,
   * whatever it is called, and the object holds nothing else. A module leaves out an optional
   * field that holds nothing, which is read as `null`, and writes one that holds something as what
   * it holds: an optional field holding `null` is not one a module writes.
   */
  #readFields(declaration: Declaration & { is: "product" }, members: Map<string, unknown>,
    into: Record<string, unknown>, beside: readonly string[]): Record<string, unknown> {
    this.#only(keyOf(declaration), members, [...beside, ...declaration.fields.map((field) => field.name)]);
    for (const field of declaration.fields) {
      if (members.has(field.name)) {
        into[field.name] = this.read(field.type.is === "option" ? field.type.of : field.type, members.get(field.name));
      } else if (field.type.is === "option") {
        into[field.name] = null;
      } else {
        throw new ProtocolViolation(`the module left out ${field.name}, which ${keyOf(declaration)} requires`);
      }
    }
    return into;
  }

  #readAlternative(cases: readonly Shape[], form: Form, written: unknown): unknown {
    if (form.is === "enumeration") {
      const chosen = cases.find((each) => tagOf(each) === written);
      if (chosen === undefined) {
        throw new ProtocolViolation(`the module wrote ${describe(written)}, which is none of its type's cases`);
      }
      return written;
    }
    const members = this.#members(written);
    const tag = members.get(form.tag);
    const chosen = cases.find((each) => tagOf(each) === tag);
    if (chosen === undefined) {
      throw new ProtocolViolation(`the module wrote a case tagged ${describe(tag)}, which is none of its type's`);
    }
    const into: Record<string, unknown> = { [form.tag]: tag };
    if (chosen.is === "declared") {
      const declaration = this.#declaration(chosen);
      if (declaration.is === "unit") {
        this.#only(tagOf(chosen), members, [form.tag]);
        return into;
      }
      if (declaration.is === "product") {
        return this.#readFields(declaration, members, into, [form.tag]);
      }
    }
    // A newtype or a primitive is what it is written as, under a member of its own beside the tag.
    this.#only(tagOf(chosen), members, [form.tag, form.contents]);
    if (!members.has(form.contents)) {
      throw new ProtocolViolation(`the module left out ${form.contents}, which the case ${tagOf(chosen)} holds its value under`);
    }
    into[form.contents] = this.read(chosen, members.get(form.contents));
    return into;
  }

  /** Refuses an object of `what` holding a member none of `known` names. */
  #only(what: string, members: Map<string, unknown>, known: readonly string[]): void {
    const unknown = [...members.keys()].filter((name) => !known.includes(name));
    if (unknown.length > 0) {
      throw new ProtocolViolation(`the module wrote ${unknown.map((name) => JSON.stringify(name)).join(", ")} in a `
        + `${what}, which has no such member`);
    }
  }

  #writtenDeclared(declaration: Declaration, value: unknown): unknown {
    switch (declaration.is) {
      case "product":
        return isRecord(value) ? this.#writtenFields(declaration, value, new Map()) : value;
      case "newtype":
        return this.written(declaration.wraps, value);
      case "unit":
        return isRecord(value) ? new Map() : value;
      case "sum":
        return this.#writtenAlternative(declaration.cases, declaration.form, value);
    }
  }

  /**
   * The fields of a record, beside what `into` already holds, a case's tag: each as what reading it
   * answers, written as the field's type. One that reads as nothing is left out, which the module
   * reads as it reads one that is not there; and so is an optional one that holds nothing, `null`,
   * as the module itself writes it.
   */
  #writtenFields(declaration: Declaration & { is: "product" }, value: object, into: Map<string, unknown>):
    Map<string, unknown> {
    for (const field of declaration.fields) {
      const each = fieldOf(value, field.name);
      if (each !== undefined && !(each === null && field.type.is === "option")) {
        into.set(field.name, this.written(field.type, each));
      }
    }
    return into;
  }

  #writtenAlternative(cases: readonly Shape[], form: Form, value: unknown): unknown {
    if (form.is === "enumeration" || !isRecord(value)) {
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
        return this.#writtenFields(declaration, value, into);
      }
      if (declaration.is === "unit") {
        return into;
      }
    }
    const contents = fieldOf(value, form.contents);
    if (contents !== undefined) {
      into.set(form.contents, this.written(chosen, contents));
    }
    return into;
  }

  #formedDeclared(declaration: Declaration, value: unknown, emptyAsNothing: boolean): unknown {
    switch (declaration.is) {
      case "product":
        return this.#formedObject(value, emptyAsNothing, () => fieldsOf(declaration));
      case "newtype":
        return this.formed(declaration.wraps, value, emptyAsNothing);
      case "unit":
        return value;
      case "sum":
        return this.#formedAlternative(declaration.cases, declaration.form, value, emptyAsNothing);
    }
  }

  #formedAlternative(cases: readonly Shape[], form: Form, value: unknown, emptyAsNothing: boolean): unknown {
    if (form.is === "enumeration") {
      return value;
    }
    return this.#formedObject(value, emptyAsNothing, (members) => {
      const tag = members.get(form.tag);
      const chosen = cases.find((each) => tagOf(each) === tag);
      if (chosen === undefined) {
        return () => undefined;
      }
      const declaration = chosen.is === "declared" ? this.#declaration(chosen) : undefined;
      if (declaration?.is === "product") {
        return fieldsOf(declaration);
      }
      if (declaration?.is === "unit") {
        return () => undefined;
      }
      return (name) => name === form.contents ? chosen : undefined;
    });
  }

  /**
   * An object of a form's value, as Raoh reads one: every member it holds, each read once, and
   * kept; those `typed` gives a shape for, from what the members are, are read as `formed` reads
   * a value of that shape. What is no object Raoh reads is left as it is.
   */
  #formedObject(value: unknown, emptyAsNothing: boolean,
    typed: (members: ReadonlyMap<string, unknown>) => (name: string) => Shape | undefined): unknown {
    const owned = isObject(value) ? ownMembersOf(value) : undefined;
    if (owned === undefined) {
      return value;
    }
    const members = new Map(owned);
    const shapeOf = typed(members);
    for (const [name, each] of members) {
      const shape = shapeOf(name);
      if (shape !== undefined) {
        members.set(name, this.formed(shape, each, emptyAsNothing));
      }
    }
    return members;
  }

  #members(written: unknown): Map<string, unknown> {
    if (!(written instanceof Map)) {
      throw new ProtocolViolation(`the module wrote ${describe(written)} where its type has an object`);
    }
    return written as Map<string, unknown>;
  }

  #elements(written: unknown): unknown[] {
    if (!Array.isArray(written)) {
      throw new ProtocolViolation(`the module wrote ${describe(written)} where its type has an array`);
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

const mapEntries = Map.prototype.entries;

/** Whether any property `value` holds of its own is a getter or a setter, and not data. */
function holdsAGetter(value: object): boolean {
  return Object.values(Object.getOwnPropertyDescriptors(value)).some((held) => !("value" in held));
}

/**
 * An object's members as Raoh observes them, which is what it writes to the module: a `Map`'s
 * entries as `Map` itself holds them, whatever class extends it, or the object's own enumerable
 * properties, as data. Raoh runs no code of the program's to read a value, so an object with a
 * getter among them is no object of its input model: it is answered as nothing here, and left as
 * it is, for Raoh to refuse. Raoh's `membersOf` reads them so and is not exported; a test holds
 * this to what Raoh's `stringify` writes of every kind of object.
 */
function ownMembersOf(value: object): [string, unknown][] | undefined {
  if (value instanceof Map) {
    return [...mapEntries.call(value as Map<string, unknown>)];
  }
  const members: [string, unknown][] = [];
  for (const [name, held] of Object.entries(Object.getOwnPropertyDescriptors(value))) {
    if (!held.enumerable) {
      continue;
    }
    if (!("value" in held)) {
      return undefined;
    }
    members.push([name, held.value]);
  }
  return members;
}

/**
 * What reading `name` of a record answers, as TypeScript reads a field of its type: whatever the
 * object is, a `Map` included, since its type is a record and not a map. A property of its own, or
 * one a prototype holds, a getter or data, is read; what `Object.prototype` holds, which every
 * object answers, is no field of the value's. Nor is a function a prototype holds: no type a field
 * has is a function, so that is a method, or the class itself under `constructor`. Each reads as
 * nothing.
 */
function fieldOf(value: object, name: string): unknown {
  for (let at: object | null = value; at !== null && at !== Object.prototype; at = Object.getPrototypeOf(at)) {
    const held = Object.getOwnPropertyDescriptor(at, name);
    if (held === undefined) {
      continue;
    }
    if (at !== value && typeof held.value === "function") {
      return undefined;
    }
    return Reflect.get(value, name);
  }
  return undefined;
}

/** Whether `value` is an object a record of the binding's types can be: any object but an array. */
function isRecord(value: unknown): value is object {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

/**
 * A map of the binding's types, each value as `written` writes it: its entries are what iterating
 * it gives, as a `ReadonlyMap` answers them whatever class it is.
 *
 * @throws TypeError where iterating it gives something other than entries
 */
function entriesWritten(value: Iterable<unknown>, written: (each: unknown) => unknown): Map<unknown, unknown> {
  const map = new Map<unknown, unknown>();
  for (const entry of value) {
    if (!Array.isArray(entry) || entry.length !== 2) {
      throw new TypeError(`a map is handed over as what iterating it gives, its entries, and this gave ${String(entry)}`);
    }
    map.set(entry[0], written(entry[1]));
  }
  return map;
}

/** The shape of each field a product declares, by its name. */
function fieldsOf(declaration: Declaration & { is: "product" }): (name: string) => Shape | undefined {
  return (name) => declaration.fields.find((field) => field.name === name)?.type;
}

/** Whether `value` is an object a page iterates, and no text. */
function iterable(value: unknown): value is Iterable<unknown> {
  return typeof value === "object" && value !== null
    && typeof (value as { [Symbol.iterator]?: unknown })[Symbol.iterator] === "function";
}
