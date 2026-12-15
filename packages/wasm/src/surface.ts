// What `souther:surface` says, version 5, as types, and the one place a surface is read.
//
// The compiler's `TheSurfaceChangesOnlyWithItsVersionTest` holds what a surface of a version says
// to a file named for it; these are what that file says, for a reader written in TypeScript.
//
// A surface is read once, by `readSurface`, and what it answers is a surface everything after it
// takes at its word: every member is what its type says, nothing is there that a compiler does not
// write, every name it refers to is declared, and nothing in it can be read two ways. Nothing that
// reads a surface checks any of that again, and nothing but `readSurface` makes a `Surface`: the
// type says it was read, and what it declares is kept beside it from the reading (`declarationsOf`).
//
// What a compiler writes where is narrower than one shape everywhere. A behavior's parameter is
// what a boundary reads, its answer what a boundary writes, a union among them; a field or what a
// newtype wraps is what a codec reads and writes, the one place an optional stands, and never an
// optional of an optional; a case is a declaration or a primitive; a map's key is one of the few
// types written as text. Each place is read by what the compiler writes there
// (`CheckedBoundaryInput`, `CheckedBoundaryOutput`, `CheckedCodecShape`, `MapKeyRepresentation`),
// so a shape the compiler cannot write anywhere is refused where it stands.

import {
  type Decoder, JsonNumber, bool, discriminate, field, int, lazy, list, literal, object, oneOf, optionalField,
  parse, string,
} from "@raoh/core";

/** Which version of the surface this reads. */
export const SURFACE_VERSION = 5;

/** A scalar, by the name the surface gives it. */
export type Scalar =
  | "string" | "int" | "bool" | "decimal" | "date" | "time" | "datetime" | "instant";

/** A scalar written as text a calendar or a clock reads. */
export type Temporal = "date" | "time" | "datetime" | "instant";

/**
 * A scalar a map is keyed by: text, or a temporal, each written as the text it is everywhere else.
 * A number or a yes or no is written as itself, and a type is not written two ways by where it
 * stands, so none of those keys a map.
 */
export type KeyScalar = "string" | Temporal;

/** What a case of an alternative is: a declaration, or a primitive. */
export type CaseShape =
  | { readonly is: "scalar"; readonly scalar: Scalar }
  | { readonly is: "declared"; readonly module: string; readonly name: string };

/**
 * What a map is keyed by: a scalar written as text, or a declaration, which is a key where it is
 * an enumeration or a newtype over a key (`keyTextOf`), and the surface's reader refuses it
 * otherwise.
 */
export type KeyShape =
  | { readonly is: "scalar"; readonly scalar: KeyScalar }
  | { readonly is: "declared"; readonly module: string; readonly name: string };

/** A type a value is written as, holding something wherever it stands. */
export type Present =
  | CaseShape
  | { readonly is: "list"; readonly of: Shape }
  | { readonly is: "set"; readonly of: Shape }
  | { readonly is: "map"; readonly key: KeyShape; readonly value: Shape }
  | {
    readonly is: "union";
    readonly members: readonly CaseShape[];
    readonly crossing: { readonly cases: readonly CaseShape[]; readonly form: Form };
  };

/** A type a value is written as: one that holds something, or an optional one of those. */
export type Shape = Present | { readonly is: "option"; readonly of: Present };

/** How a set of alternatives travels. */
export type Form =
  | { readonly is: "enumeration" }
  | { readonly is: "discriminated"; readonly tag: string; readonly contents: string };

/** What a behavior declares its answer keeps: where the module holds it, and each rule. */
export interface Ensures {
  readonly held: "callee" | "crossing";
  readonly rules: readonly { readonly name: string | null; readonly case: CaseShape | null }[];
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
  readonly parameters: readonly { readonly name: string | null; readonly type: Present }[];
  readonly answers: Present;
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
  | { readonly is: "sum"; readonly cases: readonly CaseShape[]; readonly form: Form }
  | { readonly is: "unit" }
);

/** What a surface says, as a document: what `readSurface` reads, before anything is taken at its word. */
export interface SurfaceDocument {
  readonly version: number;
  readonly modules: readonly { readonly name: string; readonly behaviors: readonly Behavior[] }[];
  readonly declarations: readonly Declaration[];
}

declare const READ: unique symbol;

/**
 * A surface `readSurface` read, and nothing else: what takes one takes it at its word, and a
 * document that only looks like one is not one.
 */
export type Surface = SurfaceDocument & { readonly [READ]: true };

/** What each surface `readSurface` answered declares, by its keys, kept from the reading. */
const DECLARED = new WeakMap<object, ReadonlyMap<string, Declaration>>();

/**
 * The declarations of `surface` by their keys (`keyOf`), each key one declaration's.
 *
 * @throws Error for a surface `readSurface` did not answer, which only a cast makes
 */
export function declarationsOf(surface: Surface): ReadonlyMap<string, Declaration> {
  const declared = DECLARED.get(surface);
  if (declared === undefined) {
    throw new Error("a surface is one readSurface read, and this one was not");
  }
  return declared;
}

/** How a primitive standing as a case of an alternative is tagged: by its name in the language. */
const PRIMITIVE_TAGS: Readonly<Record<Scalar, string>> = {
  string: "String", int: "Int", bool: "Bool", decimal: "Decimal",
  date: "Date", time: "Time", datetime: "DateTime", instant: "Instant",
};

/** What a case of an alternative is tagged with where it travels: its declaration's name, or its primitive's. */
export function tagOf(shape: CaseShape): string {
  return shape.is === "declared" ? shape.name : PRIMITIVE_TAGS[shape.scalar];
}

/**
 * A declaration's or a behavior's name with its module's, which is what tells it from every other
 * of its kind: what the binding finds a type by, and what a behavior is exported, called and
 * supplied under (`WasmCompiler.exportName`).
 *
 * One key is one name because a name holds no `.`, so the last one is where the module ends; and
 * what a binding calls the type is this key with a `$` for each `.`, which is one type's because
 * neither part holds a `$`. A surface a Souther compiler wrote holds neither. One written by hand
 * may, and `a.b` declaring `C` would then be `a` declaring `b.C`; so a part that holds one is
 * refused here, where the two are made one string, whoever handed the surface over.
 */
export function keyOf(named: { readonly module: string; readonly name: string }): string {
  const { module, name } = named;
  if (module.includes("$") || name.includes("$") || name.includes(".")) {
    throw new Error(`${JSON.stringify(name)} of the module ${JSON.stringify(module)} is no name a `
      + "model declares: a module's name holds no $, and a declaration's or a behavior's neither a $ nor a .");
  }
  return `${module}.${name}`;
}

/** A behavior's key ({@link keyOf}), which is what it is exported, called and supplied under. */
export function behaviorKeyOf(module: { readonly name: string }, behavior: Behavior): string {
  return keyOf({ module: module.name, name: behavior.name });
}

/**
 * What a map's key is written as: its text, a temporal's text, or the name of one of `cases`.
 * Every key of one map is written one of these ways, whatever declaration it is reached through.
 */
export type KeyText =
  | { readonly is: "text" }
  | { readonly is: "temporal"; readonly scalar: Temporal }
  | { readonly is: "case"; readonly cases: readonly CaseShape[] };

/**
 * What a key of `key` is written as, or `undefined` where `key` is no key: a newtype is a key
 * exactly where what it wraps is one, and is written as that is; an enumeration is written as its
 * case's name; anything else a model declares is no key (`MapKeyRepresentation`). The one place
 * this is decided, for the surface's reader, which refuses a map keyed by what is no key, and for
 * what reads a key, which reads it as this says.
 */
export function keyTextOf(key: KeyShape, declared: ReadonlyMap<string, Declaration>): KeyText | undefined {
  const seen = new Set<string>();
  let at: Shape = key;
  for (;;) {
    if (at.is === "scalar") {
      return at.scalar === "string" ? { is: "text" }
        : at.scalar === "date" || at.scalar === "time" || at.scalar === "datetime" || at.scalar === "instant"
          ? { is: "temporal", scalar: at.scalar } : undefined;
    }
    if (at.is !== "declared" || seen.has(keyOf(at))) {
      return undefined;
    }
    seen.add(keyOf(at));
    const declaration = declared.get(keyOf(at));
    if (declaration?.is === "sum") {
      return declaration.form.is === "enumeration" ? { is: "case", cases: declaration.cases } : undefined;
    }
    if (declaration?.is !== "newtype") {
      return undefined;
    }
    at = declaration.wraps;
  }
}

const utf8 = new TextDecoder("utf-8", { fatal: true });

/**
 * The surface `bytes` say, read as a Souther compiler writes one and refused otherwise.
 *
 * Read in four steps, each over what the one before it settled: the bytes as JSON, read as Raoh
 * reads it, so a member written twice or a lone surrogate is refused; the version, alone, so a
 * surface of another is said to be one and not misread as this; the structure, every member of the
 * type it is, every shape the one the compiler writes where it stands, and none that a compiler
 * does not write; and what the members say of each other, so that nothing a reader asks of the
 * surface has two answers or none. What it answers is frozen all the way down, so no one holding
 * it can make it say something else.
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
  const declared = related(read.value);
  const surface = frozen(read.value) as Surface;
  DECLARED.set(surface, declared);
  return surface;
}

/** A string that is one of `texts`, as written: the surface spells each of its words one way. */
function oneOfTexts<const S extends readonly string[]>(...texts: S): Decoder<S[number]> {
  return oneOf(...texts.map((each) => literal(each))) as Decoder<S[number]>;
}

const is = <const L extends string>(tag: L) => field("is", literal(tag));

const text = string();
const maybeText = string().nullable();

const SCALAR: Decoder<Scalar> = oneOfTexts("string", "int", "bool", "decimal", "date", "time", "datetime", "instant");

const KEY_SCALAR: Decoder<KeyScalar> = oneOfTexts("string", "date", "time", "datetime", "instant");

const FORM: Decoder<Form> = discriminate("is", {
  enumeration: object(is("enumeration")).strict().map((): Form => ({ is: "enumeration" })),
  discriminated: object(is("discriminated"), field("tag", text), field("contents", text)).strict()
    .map(([, tag, contents]): Form => ({ is: "discriminated", tag, contents })),
});

const SCALAR_SHAPE = object(is("scalar"), field("scalar", SCALAR)).strict()
  .map(([, scalar]): CaseShape => ({ is: "scalar", scalar }));

const DECLARED_SHAPE = object(is("declared"), field("module", text), field("name", text)).strict()
  .map(([, module, name]): CaseShape & KeyShape => ({ is: "declared", module, name }));

/** A case of an alternative, a member of a union, or what a rule of what an answer keeps is held of. */
const CASE: Decoder<CaseShape> = discriminate("is", { scalar: SCALAR_SHAPE, declared: DECLARED_SHAPE });

/** What a map is keyed by (`MapKeyRepresentation`). */
const KEY: Decoder<KeyShape> = discriminate("is", {
  scalar: object(is("scalar"), field("scalar", KEY_SCALAR)).strict()
    .map(([, scalar]): KeyShape => ({ is: "scalar", scalar })),
  declared: DECLARED_SHAPE,
});

/** What a union is written as: its members as the model wrote them, and how a value of it crosses. */
const UNION = object(is("union"), field("members", list(CASE)),
  field("crossing", object(field("cases", list(CASE)), field("form", FORM)).strict()
    .map(([cases, form]) => ({ cases, form })))).strict()
  .map(([, members, crossing]): Present => ({ is: "union", members, crossing }));

/** The shapes every place has: a case, and each collection, holding what `inner` reads. */
function holding(inner: () => Decoder<Shape>) {
  const of = lazy(inner);
  return {
    scalar: SCALAR_SHAPE,
    declared: DECLARED_SHAPE,
    list: object(is("list"), field("of", of)).strict().map(([, held]): Present => ({ is: "list", of: held })),
    set: object(is("set"), field("of", of)).strict().map(([, held]): Present => ({ is: "set", of: held })),
    map: object(is("map"), field("key", KEY), field("value", of)).strict()
      .map(([, key, value]): Present => ({ is: "map", key, value })),
  };
}

/** What a behavior is given (`CheckedBoundaryInput`): no optional, and no union. */
const INPUT: Decoder<Present> = discriminate("is", holding(() => INPUT));

/** What a behavior answers (`CheckedBoundaryOutput`): no optional, and a union among them. */
const OUTPUT: Decoder<Present> = discriminate("is", { ...holding(() => OUTPUT), union: UNION });

/** What a codec reads where it holds something (`CheckedCodecShape.Bare`). */
const BARE: Decoder<Present> = discriminate("is", holding(() => CODEC));

/** What a field holds and a newtype wraps (`CheckedCodecShape`): an optional, of what is not one. */
const CODEC: Decoder<Shape> = discriminate("is", {
  ...holding(() => CODEC),
  option: object(is("option"), field("of", BARE)).strict().map(([, of]): Shape => ({ is: "option", of })),
});

const ENSURES: Decoder<Ensures> = object(
  field("held", oneOfTexts("callee", "crossing")),
  field("rules", list(object(field("name", maybeText), field("case", CASE.nullable())).strict()
    .map(([name, held]) => ({ name, case: held })))),
).strict().map(([held, rules]) => ({ held, rules }));

const BEHAVIOR: Decoder<Behavior> = object(
  field("name", text),
  optionalField("export", text),
  field("published", bool()),
  field("implementation", oneOfTexts("here", "injected", "unwritten", "elsewhere")),
  optionalField("reachOut", int()),
  optionalField("ensures", ENSURES),
  field("parameters", list(object(field("name", maybeText), field("type", INPUT)).strict()
    .map(([name, type]) => ({ name, type })))),
  field("answers", OUTPUT),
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
  product: object(...NAMED, is("product"), field("fields", list(object(field("name", text), field("type", CODEC))
    .strict().map(([name, type]) => ({ name, type })))), field("rules", RULES)).strict()
    .map(([module, name, by, published, decode, , fields, rules]): Declaration =>
      ({ ...namedOf(module, name, by, published, decode), is: "product", fields, rules })),
  newtype: object(...NAMED, is("newtype"), field("wraps", CODEC), field("rules", RULES)).strict()
    .map(([module, name, by, published, decode, , wraps, rules]): Declaration =>
      ({ ...namedOf(module, name, by, published, decode), is: "newtype", wraps, rules })),
  sum: object(...NAMED, is("sum"), field("cases", list(CASE)), field("form", FORM)).strict()
    .map(([module, name, by, published, decode, , cases, form]): Declaration =>
      ({ ...namedOf(module, name, by, published, decode), is: "sum", cases, form })),
  unit: object(...NAMED, is("unit")).strict()
    .map(([module, name, by, published, decode]): Declaration =>
      ({ ...namedOf(module, name, by, published, decode), is: "unit" })),
});

const SURFACE: Decoder<SurfaceDocument> = object(
  field("version", int()),
  field("modules", list(object(field("name", text), field("behaviors", list(BEHAVIOR))).strict()
    .map(([name, behaviors]) => ({ name, behaviors })))),
  field("declarations", list(DECLARATION)),
).strict().map(([version, modules, declarations]) => ({ version, modules, declarations }));

/** Refuses a surface for what one of its members says of another. */
function refuse(what: string): never {
  throw new Error(`this module's surface is not one a Souther compiler writes: ${what}`);
}

/** A key {@link keyOf} makes, or the surface refused for a name it makes none of. */
function keyed(key: () => string): string {
  try {
    return key();
  } catch (cause) {
    return refuse((cause as Error).message);
  }
}

/** What identifies a case of an alternative among the others: its declaration, or its primitive. */
function identityOf(shape: CaseShape): string {
  return shape.is === "declared" ? `declared ${keyOf(shape)}` : `scalar ${shape.scalar}`;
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
 * of anything a reader finds by its name, a name that is declared nowhere, a newtype that wraps
 * itself, a map keyed by what is no key, a number given twice or outside the ones given out,
 * alternatives that cannot be told apart where they travel, a union whose cases are not what its
 * members descend to, and a behavior whose export or call out is not what its module and
 * implementation say. Answers its declarations by their keys.
 */
function related(surface: SurfaceDocument): Map<string, Declaration> {
  once(surface.modules.map((module) => module.name), (name) => `the module ${name} is there twice`);
  const declared = new Map<string, Declaration>();
  for (const each of surface.declarations) {
    const key = keyed(() => keyOf(each));
    if (declared.has(key)) {
      refuse(`this surface declares ${key} twice`);
    }
    declared.set(key, each);
  }
  const declarationOf = (shape: CaseShape & { is: "declared" }): Declaration =>
    declared.get(keyOf(shape)) ?? refuse(`${keyOf(shape)} is named and declared nowhere`);

  /** Refuses a set of alternatives that cannot be told apart in the form they travel in. */
  const alternatives = (cases: readonly CaseShape[], form: Form, of: string): void => {
    if (cases.length === 0) {
      refuse(`${of} has no case`);
    }
    for (const each of cases) {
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
  const atoms = (members: readonly CaseShape[]): CaseShape[] => {
    const leaves = new Map<string, CaseShape>();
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
        shapeHolds(shape.key, at);
        if (keyTextOf(shape.key, declared) === undefined) {
          refuse(`${at} has a map keyed by ${shape.key.is === "declared" ? keyOf(shape.key) : shape.key.scalar}, `
            + "which is neither an enumeration nor a newtype over a key");
        }
        shapeHolds(shape.value, at);
        return;
      case "union": {
        shape.members.forEach((member) => shapeHolds(member, at));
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

  // A newtype is written as what it wraps, so one that comes back to itself is written as nothing.
  for (const each of surface.declarations) {
    const seen = new Set<string>();
    for (let at: Declaration | undefined = each; at?.is === "newtype" && at.wraps.is === "declared";) {
      seen.add(keyOf(at));
      if (seen.has(keyOf(at.wraps))) {
        refuse(`${keyOf(each)} is a newtype that comes back to ${keyOf(at.wraps)}, and wraps no value`);
      }
      at = declared.get(keyOf(at.wraps));
    }
  }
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

  // Every behavior is found by its key, wherever it is found: exported, called and supplied under
  // it. So the key is what is asked to be one behavior's, and an export, which is the key, is then
  // one behavior's too.
  const behaviors = surface.modules.flatMap((module) => module.behaviors
    .map((behavior) => ({ behavior, named: keyed(() => behaviorKeyOf(module, behavior)) })));
  once(behaviors.map((it) => it.named), (named) => `this surface has two behaviors called ${named}`);
  const reachOut: number[] = [];
  for (const { behavior, named } of behaviors) {
    if (behavior.published !== (behavior.export !== undefined)) {
      refuse(`${named} is ${behavior.published ? "" : "not "}published, and ${behavior.export === undefined ? "has no" : "has an"} export`);
    }
    if (behavior.export !== undefined && behavior.export !== named) {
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
  numbered(reachOut, "reachOut");
  return declared;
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
