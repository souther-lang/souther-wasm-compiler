// What a value of a type the surface names is, on either side of the boundary.
//
// The module reads and writes JSON, and JSON has one kind of number. The surface says which type
// each value is, so what crosses is read as the type says: an `Int` a `bigint` and a `Decimal` a
// Raoh `Decimal`, as Raoh's `long()` and `decimal()` give them, so nothing a model counts or prices
// is rounded or loses the places it was written to. What a page hands over needs no such reading:
// Raoh writes a `bigint`, a `Decimal` and a JavaScript number as the numbers they are.
//
// A form is the one place a page holds text where the model holds something else: every box is a
// string. So a value can also be read as a form gives it, text standing where a number or a yes or
// no is read as the JSON value it spells: what the text is decides it, and nothing else. Text that
// spells no such value is left as it was typed, and the model says what is wrong with it, where it
// is, as it says of any other value. What an empty box means is not something the text says: an
// optional String holds the empty string as well as nothing, so that an empty box is nothing is a
// page's to choose (FormPolicy), and not read off the type.
//
// A value a page holds is one of two kinds of JavaScript object, and never both. A record's names
// are the ones its type declares, so it is an object holding each of them as its own property; a
// map's keys are whatever the model put in it, so it is a `Map`, where no key is a member JavaScript
// gives every object. Nothing is `null` wherever a value is read, a field included: a module that
// leaves an optional field out wrote the same value as one that writes `null`, and a page reads one
// value.

import { Decimal, JsonNumber, kindOf } from "@raoh/core";
import { type Declaration, declaredIn, type Form, keyOf, type Scalar, type Shape, type Surface, tagOf } from "./surface.ts";

/** A JSON number, as RFC 8259 writes one: what text in a box must be to be read as a number. */
const NUMBER = /^-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?$/;

/** What a page chooses of how its form is read, beyond what the text spells. */
export interface FormPolicy {
  /** Whether an empty string where the type has an optional value is read as nothing. */
  readonly emptyAsNothing: boolean;
}

/** A form read as its text spells it, and as nothing else. */
export const AS_TYPED: FormPolicy = { emptyAsNothing: false };

/** The types a program's values are, by the declarations its surface names. */
export class Values {
  readonly #declared: ReadonlyMap<string, Declaration>;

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
        if (written instanceof JsonNumber) {
          return this.#number(shape.scalar, written.lexeme);
        }
        return written;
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
   * A value as a form gives it, as the module reads a value of `shape`: a string where a number is
   * read as the number it spells, and a string where a yes or no is read as `true` or `false` where
   * it is one of those; and, where `policy` says so, an empty string where the type has an optional
   * value as nothing. Everything else is left as it was given, for the model to read and to say
   * what is wrong with.
   */
  typed(shape: Shape, given: unknown, policy: FormPolicy): unknown {
    switch (shape.is) {
      case "scalar":
        if (typeof given === "string") {
          if ((shape.scalar === "int" || shape.scalar === "decimal") && NUMBER.test(given)) {
            return new JsonNumber(given);
          }
          if (shape.scalar === "bool" && (given === "true" || given === "false")) {
            return given === "true";
          }
        }
        return given;
      case "declared":
        return this.#typedDeclared(this.#declaration(shape), given, policy);
      case "list":
      case "set":
        return Array.isArray(given) ? given.map((each) => this.typed(shape.of, each, policy)) : given;
      case "map":
        return isObject(given)
          ? new Map(membersOf(given).map(([name, each]) => [name, this.typed(shape.value, each, policy)]))
          : given;
      case "option":
        return policy.emptyAsNothing && given === "" ? null : this.typed(shape.of, given, policy);
      case "union":
        return this.#typedAlternative(shape.crossing.cases, shape.crossing.form, given, policy);
    }
  }

  #number(scalar: Scalar, lexeme: string): unknown {
    switch (scalar) {
      case "int":
        return BigInt(lexeme);
      case "decimal":
        return Decimal.parse(lexeme);
      default:
        throw new Error(`the module wrote the number ${lexeme} where a ${scalar} is`);
    }
  }

  #declaration(shape: { readonly module: string; readonly name: string }): Declaration {
    const declaration = this.#declared.get(keyOf(shape));
    if (declaration === undefined) {
      throw new Error(`${keyOf(shape)} is a type this program's surface does not declare`);
    }
    return declaration;
  }

  #readDeclared(declaration: Declaration, written: unknown): unknown {
    switch (declaration.is) {
      case "product":
        return this.#readFields(declaration, written, {});
      case "newtype":
        return this.read(declaration.wraps, written);
      case "unit":
        return Object.fromEntries(this.#members(written));
      case "sum":
        return this.#readAlternative(declaration.cases, declaration.form, written);
    }
  }

  /**
   * The fields of a product the module wrote, beside what `into` already holds: the tag of a case.
   * Every field the type declares is one of the object's own properties, whatever it is called, and
   * one the module left out, which only an optional field is, holds nothing: `null`.
   */
  #readFields(declaration: Declaration & { is: "product" }, written: unknown, into: Record<string, unknown>):
    Record<string, unknown> {
    const members = this.#members(written);
    for (const field of declaration.fields) {
      into[field.name] = this.read(field.type, members.has(field.name) ? members.get(field.name) : null);
    }
    return into;
  }

  #readAlternative(cases: readonly Shape[], form: Form, written: unknown): unknown {
    if (form.is === "enumeration") {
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

  #typedDeclared(declaration: Declaration, given: unknown, policy: FormPolicy): unknown {
    switch (declaration.is) {
      case "product":
        return this.#typedFields(declaration, given, policy);
      case "newtype":
        return this.typed(declaration.wraps, given, policy);
      case "unit":
        return given;
      case "sum":
        return this.#typedAlternative(declaration.cases, declaration.form, given, policy);
    }
  }

  /** A product a form gives, each field the form read of it read as the field's type, and any other
   *  member left as it is, for the model to refuse. */
  #typedFields(declaration: Declaration & { is: "product" }, given: unknown, policy: FormPolicy): unknown {
    if (!isObject(given)) {
      return given;
    }
    const types = new Map(declaration.fields.map((field) => [field.name, field.type]));
    return new Map(membersOf(given).map(([name, each]) => {
      const type = types.get(name);
      return [name, type === undefined ? each : this.typed(type, each, policy)];
    }));
  }

  #typedAlternative(cases: readonly Shape[], form: Form, given: unknown, policy: FormPolicy): unknown {
    if (form.is === "enumeration" || !isObject(given)) {
      return given;
    }
    const members = new Map(membersOf(given));
    const chosen = cases.find((each) => tagOf(each) === members.get(form.tag));
    if (chosen === undefined) {
      return given;
    }
    if (chosen.is === "declared") {
      const declaration = this.#declaration(chosen);
      if (declaration.is === "product") {
        return this.#typedFields(declaration, given, policy);
      }
      if (declaration.is === "unit") {
        return given;
      }
    }
    if (members.has(form.contents)) {
      members.set(form.contents, this.typed(chosen, members.get(form.contents), policy));
    }
    return members;
  }

  #members(written: unknown): Map<string, unknown> {
    if (!(written instanceof Map)) {
      throw new Error("the module wrote something other than an object where its type has one");
    }
    return written as Map<string, unknown>;
  }

  #elements(written: unknown): unknown[] {
    if (!Array.isArray(written)) {
      throw new Error("the module wrote something other than an array where its type has one");
    }
    return written;
  }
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

/**
 * The members of an object as Raoh writes it to the module, in order: a `Map`'s entries, or an
 * object's own properties, and never a member its prototype has.
 */
function membersOf(value: object): [string, unknown][] {
  return value instanceof Map ? [...(value as Map<string, unknown>)] : Object.entries(value);
}
