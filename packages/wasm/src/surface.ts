// What `souther:surface` says, version 5, as types, and the one place a surface is read.
//
// The compiler's `TheSurfaceChangesOnlyWithItsVersionTest` holds what a surface of a version says
// to a file named for it; these are what that file says, for a reader written in TypeScript.
//
// A surface is read once, by `readSurface`, and what it answers is a surface everything after it
// takes at its word: every member is what its type says, nothing is there that a compiler does not
// write, every name it refers to is declared, and nothing in it can be read two ways. Nothing that
// reads a surface checks any of that again.

import {
  type Decoder, JsonNumber, bool, discriminate, field, int, lazy, list, literal, object, oneOf, optionalField,
  parse, string,
} from "@raoh/core";

/** Which version of the surface this reads. */
export const SURFACE_VERSION = 5;

/** A scalar, by the name the surface gives it. */
export type Scalar =
  | "string" | "int" | "bool" | "decimal" | "date" | "time" | "datetime" | "instant";

/** A type a value is written as. */
export type Shape =
  | { readonly is: "scalar"; readonly scalar: Scalar }
  | { readonly is: "declared"; readonly module: string; readonly name: string }
  | { readonly is: "list"; readonly of: Shape }
  | { readonly is: "set"; readonly of: Shape }
  | { readonly is: "map"; readonly key: Shape; readonly value: Shape }
  | { readonly is: "option"; readonly of: Shape }
  | {
    readonly is: "union";
    readonly members: readonly Shape[];
    readonly crossing: { readonly cases: readonly Shape[]; readonly form: Form };
  };

/** How a set of alternatives travels. */
export type Form =
  | { readonly is: "enumeration" }
  | { readonly is: "discriminated"; readonly tag: string; readonly contents: string };

/** What a behavior declares its answer keeps: where the module holds it, and each rule. */
export interface Ensures {
  readonly held: "callee" | "crossing";
  readonly rules: readonly { readonly name: string | null; readonly case: Shape | null }[];
}

export interface Behavior {
  readonly name: string;
  /** What a caller calls it through, which only a behavior its module publishes has. */
  readonly export?: string;
  readonly published: boolean;
  readonly implementation: "here" | "injected" | "unwritten" | "elsewhere";
  readonly reachOut?: number;
  /**
   * What the behavior declares its answer keeps, where it declares anything: where the module
   * holds it, and each rule by its name and the case it is held of (none where it is held of every
   * answer). The module runs the rules itself; an answer that breaks one ends the call as
   * `ENSURES_NOT_HELD`, a host's answer included.
   */
  readonly ensures?: Ensures;
  readonly parameters: readonly { readonly name: string | null; readonly type: Shape }[];
  readonly answers: Shape;
}

interface Named {
  readonly module: string;
  readonly name: string;
  readonly by: "module" | "path" | "language";
  readonly published: boolean | null;
  readonly decode?: number;
}

type Rules = readonly { readonly name: string | null }[];

export type Declaration = Named & (
  | {
    readonly is: "product";
    readonly fields: readonly { readonly name: string; readonly type: Shape }[];
    readonly rules: Rules;
  }
  | { readonly is: "newtype"; readonly wraps: Shape; readonly rules: Rules }
  | { readonly is: "sum"; readonly cases: readonly Shape[]; readonly form: Form }
  | { readonly is: "unit" }
);

export interface Surface {
  readonly version: number;
  readonly modules: readonly { readonly name: string; readonly behaviors: readonly Behavior[] }[];
  readonly declarations: readonly Declaration[];
}

/** How a primitive standing as a case of an alternative is tagged: by its name in the language. */
const PRIMITIVE_TAGS: Readonly<Record<Scalar, string>> = {
  string: "String", int: "Int", bool: "Bool", decimal: "Decimal",
  date: "Date", time: "Time", datetime: "DateTime", instant: "Instant",
};

/** What a case of an alternative is tagged with where it travels: its declaration's name, or its primitive's. */
export function tagOf(shape: Shape): string {
  switch (shape.is) {
    case "declared":
      return shape.name;
    case "scalar":
      return PRIMITIVE_TAGS[shape.scalar];
    default:
      throw new Error(`a case is a declaration or a primitive, and this is ${shape.is}`);
  }
}

/**
 * A declaration's name with its module's, which is what tells it from every other.
 *
 * One key is one declaration because a name holds no `.`, so the last one is where the module
 * ends; and what a binding calls the type is this key with a `$` for each `.`, which is one type's
 * because neither part holds a `$`. A surface a Souther compiler wrote holds neither. One written
 * by hand may, and `a.b` declaring `C` would then be `a` declaring `b.C`; so a part that holds
 * one is refused here, where the two are made one string, whoever handed the surface over.
 */
export function keyOf(declaration: { readonly module: string; readonly name: string }): string {
  const { module, name } = declaration;
  if (module.includes("$") || name.includes("$") || name.includes(".")) {
    throw new Error(`${JSON.stringify(name)} of the module ${JSON.stringify(module)} is no name a `
      + "model declares: a module's name holds no $, and a declaration's neither a $ nor a .");
  }
  return `${module}.${name}`;
}

/** The declarations of a surface by their keys, refusing a surface that declares one twice. */
export function declaredIn(surface: Surface): Map<string, Declaration> {
  const declared = new Map<string, Declaration>();
  for (const each of surface.declarations) {
    const key = keyOf(each);
    if (declared.has(key)) {
      throw new Error(`this surface declares ${key} twice`);
    }
    declared.set(key, each);
  }
  return declared;
}

/** What a behavior is exported as, which is the compiler's rule (`WasmCompiler.exportName`). */
export function exportNameOf(module: string, behavior: string): string {
  return `${module}.${behavior}`;
}

const utf8 = new TextDecoder("utf-8", { fatal: true });

/**
 * The surface `bytes` say, read as a Souther compiler writes one and refused otherwise.
 *
 * Read in four steps, each over what the one before it settled: the bytes as JSON, read as Raoh
 * reads it, so a member written twice or a lone surrogate is refused; the version, alone, so a
 * surface of another is said to be one and not misread as this; the structure, every member of the
 * type it is and none that a compiler does not write; and what the members say of each other, so
 * that nothing a reader asks of the surface has two answers or none. What it answers is frozen all
 * the way down, so no one holding it can make it say something else.
 *
 * @throws Error where the bytes are not a surface of {@link SURFACE_VERSION}, saying what is wrong
 */
export function readSurface(bytes: Uint8Array): Surface {
  let written: unknown;
  try {
    written = parse(utf8.decode(bytes));
  } catch (cause) {
    throw new Error(`this module's souther:surface is not JSON: ${(cause as Error).message}`, { cause });
  }
  const version = written instanceof Map ? written.get("version") : undefined;
  if (!(version instanceof JsonNumber) || version.lexeme !== String(SURFACE_VERSION)) {
    const said = version instanceof JsonNumber ? `version ${version.lexeme}` : "of no version";
    throw new Error(`this module's surface is ${said}, and this glue reads version ${SURFACE_VERSION}`);
  }
  const read = SURFACE.decode(written);
  if (read.issues !== undefined) {
    throw new Error("this module's surface is not one a Souther compiler writes: "
      + read.issues.list.map((issue) => `${issue.path.isRoot ? "(root)" : issue.path.toString()} ${issue.code}`
        + `${issue.messageKey === issue.code ? "" : ` (${issue.messageKey})`}`).join(", "));
  }
  related(read.value);
  return frozen(read.value);
}

/** A string that is one of `texts`, as written: the surface spells each of its words one way. */
function oneOfTexts<const S extends readonly string[]>(...texts: S): Decoder<S[number]> {
  return oneOf(...texts.map((each) => literal(each))) as Decoder<S[number]>;
}

const is = <const L extends string>(tag: L) => field("is", literal(tag));

const text = string();
const maybeText = string().nullable();

const SCALAR: Decoder<Scalar> = oneOfTexts("string", "int", "bool", "decimal", "date", "time", "datetime", "instant");

const FORM: Decoder<Form> = discriminate("is", {
  enumeration: object(is("enumeration")).strict().map((): Form => ({ is: "enumeration" })),
  discriminated: object(is("discriminated"), field("tag", text), field("contents", text)).strict()
    .map(([, tag, contents]): Form => ({ is: "discriminated", tag, contents })),
});

const SHAPE: Decoder<Shape> = lazy(() => discriminate("is", {
  scalar: object(is("scalar"), field("scalar", SCALAR)).strict()
    .map(([, scalar]): Shape => ({ is: "scalar", scalar })),
  declared: object(is("declared"), field("module", text), field("name", text)).strict()
    .map(([, module, name]): Shape => ({ is: "declared", module, name })),
  list: object(is("list"), field("of", SHAPE)).strict().map(([, of]): Shape => ({ is: "list", of })),
  set: object(is("set"), field("of", SHAPE)).strict().map(([, of]): Shape => ({ is: "set", of })),
  map: object(is("map"), field("key", SHAPE), field("value", SHAPE)).strict()
    .map(([, key, value]): Shape => ({ is: "map", key, value })),
  option: object(is("option"), field("of", SHAPE)).strict().map(([, of]): Shape => ({ is: "option", of })),
  union: object(is("union"), field("members", list(SHAPE)),
    field("crossing", object(field("cases", list(SHAPE)), field("form", FORM)).strict()
      .map(([cases, form]) => ({ cases, form })))).strict()
    .map(([, members, crossing]): Shape => ({ is: "union", members, crossing })),
}));

const ENSURES: Decoder<Ensures> = object(
  field("held", oneOfTexts("callee", "crossing")),
  field("rules", list(object(field("name", maybeText), field("case", SHAPE.nullable())).strict()
    .map(([name, held]) => ({ name, case: held })))),
).strict().map(([held, rules]) => ({ held, rules }));

const BEHAVIOR: Decoder<Behavior> = object(
  field("name", text),
  optionalField("export", text),
  field("published", bool()),
  field("implementation", oneOfTexts("here", "injected", "unwritten", "elsewhere")),
  optionalField("reachOut", int()),
  optionalField("ensures", ENSURES),
  field("parameters", list(object(field("name", maybeText), field("type", SHAPE)).strict()
    .map(([name, type]) => ({ name, type })))),
  field("answers", SHAPE),
).strict().map(([name, exported, published, implementation, reachOut, ensures, parameters, answers]): Behavior => ({
  name,
  ...(exported === undefined ? {} : { export: exported }),
  published,
  implementation,
  ...(reachOut === undefined ? {} : { reachOut }),
  ...(ensures === undefined ? {} : { ensures }),
  parameters,
  answers,
}));

const RULES: Decoder<Rules> = list(object(field("name", maybeText)).strict().map(([name]) => ({ name })));

/** The members every declaration has, in the order {@link namedOf} reads them, before what its kind adds. */
const NAMED = [
  field("module", text), field("name", text), field("by", oneOfTexts("module", "path", "language")),
  field("published", bool().nullable()), optionalField("decode", int()),
] as const;

function namedOf(module: string, name: string, by: Named["by"], published: boolean | null, decode: number | undefined):
  Named {
  return { module, name, by, published, ...(decode === undefined ? {} : { decode }) };
}

const DECLARATION: Decoder<Declaration> = discriminate("is", {
  product: object(...NAMED, is("product"), field("fields", list(object(field("name", text), field("type", SHAPE))
    .strict().map(([name, type]) => ({ name, type })))), field("rules", RULES)).strict()
    .map(([module, name, by, published, decode, , fields, rules]): Declaration =>
      ({ ...namedOf(module, name, by, published, decode), is: "product", fields, rules })),
  newtype: object(...NAMED, is("newtype"), field("wraps", SHAPE), field("rules", RULES)).strict()
    .map(([module, name, by, published, decode, , wraps, rules]): Declaration =>
      ({ ...namedOf(module, name, by, published, decode), is: "newtype", wraps, rules })),
  sum: object(...NAMED, is("sum"), field("cases", list(SHAPE)), field("form", FORM)).strict()
    .map(([module, name, by, published, decode, , cases, form]): Declaration =>
      ({ ...namedOf(module, name, by, published, decode), is: "sum", cases, form })),
  unit: object(...NAMED, is("unit")).strict()
    .map(([module, name, by, published, decode]): Declaration =>
      ({ ...namedOf(module, name, by, published, decode), is: "unit" })),
});

const SURFACE: Decoder<Surface> = object(
  field("version", int()),
  field("modules", list(object(field("name", text), field("behaviors", list(BEHAVIOR))).strict()
    .map(([name, behaviors]) => ({ name, behaviors })))),
  field("declarations", list(DECLARATION)),
).strict().map(([version, modules, declarations]) => ({ version, modules, declarations }));

/** Refuses a surface for what one of its members says of another. */
function refuse(what: string): never {
  throw new Error(`this module's surface is not one a Souther compiler writes: ${what}`);
}

/** What identifies a case of an alternative among the others: its declaration, or its primitive. */
function identityOf(shape: Shape): string {
  return shape.is === "declared" ? `declared ${keyOf(shape)}` : `${shape.is} ${shape.is === "scalar" ? shape.scalar : ""}`;
}

/** Refuses the first of `names` that is there twice, as `what` says it. */
function once(names: readonly string[], what: (name: string) => string): void {
  const seen = new Set<string>();
  for (const name of names) {
    if (seen.has(name)) {
      refuse(what(name));
    }
    seen.add(name);
  }
}

/** Refuses numbers that are not each of nought to one less than how many there are, once. */
function numbered(numbers: readonly number[], what: string): void {
  const held = new Set(numbers);
  if (held.size !== numbers.length || numbers.some((each) => each < 0 || each >= numbers.length)) {
    refuse(`the ${what} numbers are ${numbers.join(", ")}, where they are each of 0 to ${numbers.length - 1} once`);
  }
}

/**
 * Refuses a surface whose members say something of each other that a compiler never writes: two
 * of anything a reader finds by its name, a name that is declared nowhere, a number given twice or
 * outside the ones given out, alternatives that cannot be told apart where they travel, a union
 * whose cases are not what its members descend to, and a behavior whose export or call out is not
 * what its module and implementation say.
 */
function related(surface: Surface): void {
  once(surface.modules.map((module) => module.name), (name) => `the module ${name} is there twice`);
  const declared = (() => {
    try {
      return declaredIn(surface);
    } catch (cause) {
      return refuse((cause as Error).message);
    }
  })();
  const declarationOf = (shape: Shape & { is: "declared" }): Declaration =>
    declared.get(keyOf(shape)) ?? refuse(`${keyOf(shape)} is named and declared nowhere`);

  /** Refuses a set of alternatives that cannot be told apart in the form they travel in. */
  const alternatives = (cases: readonly Shape[], form: Form, of: string): void => {
    if (cases.length === 0) {
      refuse(`${of} has no case`);
    }
    for (const each of cases) {
      if (each.is !== "scalar" && each.is !== "declared") {
        refuse(`${of} has a ${each.is} as a case, where a case is a declaration or a primitive`);
      }
      if (each.is === "declared" && declarationOf(each).is === "sum") {
        refuse(`${of} has the sum ${keyOf(each)} as a case, where a sum's cases are the ones it descends to`);
      }
    }
    once(cases.map(identityOf), (identity) => `${of} has ${identity} as a case twice`);
    once(cases.map(tagOf), (tag) => `${of} has two cases tagged ${tag}`);
    if (form.is === "enumeration") {
      for (const each of cases) {
        if (each.is !== "declared" || declarationOf(each).is !== "unit") {
          refuse(`${of} travels as an enumeration, and its case ${tagOf(each)} is no unit`);
        }
      }
    } else {
      if (form.tag === form.contents) {
        refuse(`${of} carries its tag and its contents under one key, ${form.tag}`);
      }
      for (const each of cases) {
        const held = each.is === "declared" ? declarationOf(each) : undefined;
        if (held?.is === "product" && held.fields.some((it) => it.name === form.tag)) {
          refuse(`${of} carries its tag under ${form.tag}, which its case ${tagOf(each)} has a field called`);
        }
      }
    }
  };

  /** What a union's members descend to, each sum walked into, a case reached twice kept where it was first. */
  const atoms = (members: readonly Shape[]): Shape[] => {
    const leaves = new Map<string, Shape>();
    for (const member of members) {
      const descended = member.is === "declared" ? declarationOf(member) : undefined;
      for (const leaf of descended?.is === "sum" ? descended.cases : [member]) {
        if (!leaves.has(identityOf(leaf))) {
          leaves.set(identityOf(leaf), leaf);
        }
      }
    }
    return [...leaves.values()];
  };

  const shapeHolds = (shape: Shape, at: string): void => {
    switch (shape.is) {
      case "scalar":
        return;
      case "declared":
        declarationOf(shape);
        return;
      case "list":
      case "set":
      case "option":
        shapeHolds(shape.of, at);
        return;
      case "map":
        if (shape.key.is !== "scalar" && shape.key.is !== "declared") {
          refuse(`${at} has a map keyed by a ${shape.key.is}, where a key is a declaration or a primitive`);
        }
        shapeHolds(shape.key, at);
        shapeHolds(shape.value, at);
        return;
      case "union": {
        for (const member of shape.members) {
          if (member.is !== "scalar" && member.is !== "declared") {
            refuse(`${at} has a union with a ${member.is} as a member`);
          }
          shapeHolds(member, at);
        }
        shape.crossing.cases.forEach((each) => shapeHolds(each, at));
        const descended = atoms(shape.members).map(identityOf);
        const cases = shape.crossing.cases.map(identityOf);
        if (descended.length !== cases.length || descended.some((each, place) => each !== cases[place])) {
          refuse(`${at} answers a union whose cases are ${cases.join(", ")}, where its members descend to `
            + descended.join(", "));
        }
        alternatives(shape.crossing.cases, shape.crossing.form, `the union ${at} answers`);
        return;
      }
    }
  };

  for (const each of surface.declarations) {
    const key = keyOf(each);
    if ((each.published === null) !== (each.by !== "module")) {
      refuse(`${key} is declared by ${each.by}, and says ${each.published === null ? "nothing" : "whether"} it is published`);
    }
    switch (each.is) {
      case "product":
        once(each.fields.map((it) => it.name), (name) => `${key} has two fields called ${name}`);
        each.fields.forEach((it) => shapeHolds(it.type, `${key}.${it.name}`));
        break;
      case "newtype":
        shapeHolds(each.wraps, key);
        break;
      case "sum":
        each.cases.forEach((it) => shapeHolds(it, key));
        alternatives(each.cases, each.form, key);
        break;
      case "unit":
        break;
    }
  }
  numbered(surface.declarations.flatMap((each) => each.decode === undefined ? [] : [each.decode]), "decode");

  const reachOut: number[] = [];
  for (const module of surface.modules) {
    once(module.behaviors.map((it) => it.name), (name) => `the module ${module.name} has two behaviors called ${name}`);
    for (const behavior of module.behaviors) {
      const named = `${module.name}.${behavior.name}`;
      if (behavior.published !== (behavior.export !== undefined)) {
        refuse(`${named} is ${behavior.published ? "" : "not "}published, and ${behavior.export === undefined ? "has no" : "has an"} export`);
      }
      if (behavior.export !== undefined && behavior.export !== exportNameOf(module.name, behavior.name)) {
        refuse(`${named} is exported as ${behavior.export}`);
      }
      const reached = behavior.implementation === "injected" || behavior.implementation === "elsewhere";
      if (reached !== (behavior.reachOut !== undefined)) {
        refuse(`${named} is implemented ${behavior.implementation}, and ${behavior.reachOut === undefined ? "is" : "is not"} reached out for`);
      }
      if (behavior.reachOut !== undefined) {
        reachOut.push(behavior.reachOut);
      }
      behavior.parameters.forEach((it, place) => shapeHolds(it.type, `${named}'s parameter ${place}`));
      shapeHolds(behavior.answers, named);
      behavior.ensures?.rules.forEach((rule) => rule.case === null || shapeHolds(rule.case, named));
    }
  }
  numbered(reachOut, "reachOut");
}

/** `value`, every object and array in it frozen. */
function frozen<T>(value: T): T {
  if (typeof value === "object" && value !== null && !Object.isFrozen(value)) {
    for (const each of Object.values(value)) {
      frozen(each);
    }
    Object.freeze(value);
  }
  return value;
}
