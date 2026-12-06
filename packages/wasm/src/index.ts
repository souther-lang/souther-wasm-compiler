// A Souther program, loaded and called from JavaScript.
//
// Everything the boundary is, is here: strings cross as a pointer and a length into the module's
// own memory, a caller brackets a call with a mark and a reset, and what comes back is one JSON
// object — either what the behavior answered or what the boundary would not read.
//
// Nothing in this file knows anything about a model. It is the same whatever program it loads;
// what a binding generated from a module knows is its own, and calls through this.

import { Decoder, type Issues, type Path, type Result, failed, parse, stringify } from "@raoh/core";
import { issuesIn, type Reading } from "./issues.ts";
import { type Behavior, type Shape, type Surface } from "./surface.ts";
import { REPRESENTATION, Values } from "./values.ts";

export { messageOf, messagesFor } from "./issues.ts";
export type { Reading } from "./issues.ts";
export { Decimal } from "@raoh/core";
export type { Decoder, Issue, Issues } from "@raoh/core";
export type { Surface } from "./surface.ts";

const encoder = new TextEncoder();
// Fatal, so that bytes a module wrote that are not UTF-8 are refused rather than read as other
// text with replacement characters in it.
const decoder = new TextDecoder("utf-8", { fatal: true });

/**
 * Which version of the surface this reads, and which ABI of the runtime it calls.
 *
 * A module of another is refused when it is loaded rather than read as this one: a surface of
 * another version says some things differently or not at all, and read as this one it would be
 * misread without a word. Held to what the compiler writes by
 * `TheGlueReadsWhatThisBuildWritesTest`.
 */
export const READS = { surface: 5, abi: 18 } as const;

/** Where the module says what it offers a caller, and what it reaches out for under which numbers. */
const SURFACE = "souther:surface";

/** Where an abort writes why the call ended, and how wide each field is. */
const FAILURE = { generation: 0, reason: 4, descriptor: 8, aux0: 12, aux1: 20 };

/** What each reason a call can end with is called, by the number it goes by. */
const REASONS: Readonly<Record<number, string>> = {
  1: "out of memory",
  2: "a mark the arena never gave out",
  3: "the arguments were not JSON",
  4: "a value the runtime could not read",
  5: "the answer had no place its type could hold",
  6: "division by zero",
  7: "this backend reached a state the checker settled it never would",
  8: "something that must hold did not",
  9: "a position the program said gets no value",
  10: "bounds that did not name what they were asked to name",
  11: "what a behavior answered did not keep what it promised",
  12: "a number the module gives no type under",
  13: "a supplied function answered something other than its behavior's type",
};

/** The reason a call ends with where a supplied function answered outside its behavior's type. */
const INVALID_HOST_ANSWER = 13;

/** The reason a call ends with where a position the program said gets no value was reached. */
const UNREACHABLE_REACHED = 9;

/** Where a module is: its bytes, or where to fetch them from. */
export type Source = string | URL | Response | ArrayBuffer | ArrayBufferView;

/** What answers each behavior a program reaches out for, by the name the model declares it under. */
export type Supplied = Readonly<Record<string, (...args: never[]) => unknown>>;

/**
 * What the runtime wrote about a call it ended: every field of the record, as a JVM host reads it
 * (`souther.wasm.abi.FailureRecord`). What `descriptor` and the two words mean is the reason's to
 * say, and `RuntimeAbi` says it for each.
 */
export interface FailureRecord {
  /** The reason, by the number `REASONS` names. */
  readonly reason: number;
  /** The descriptor of the type the reason is about, or zero for none. */
  readonly descriptor: number;
  /** The first word the reason carries. */
  readonly aux0: bigint;
  /** The second. */
  readonly aux1: bigint;
}

/**
 * Why a call ended without a value, where the model said so: the whole record the runtime wrote,
 * and, where the reason points at words, the words. For a position the program said gets no value,
 * `said` is what the model wrote there.
 */
export class Ended extends Error {
  readonly reason: number;
  readonly descriptor: number;
  readonly aux0: bigint;
  readonly aux1: bigint;
  /** What the model wrote where the reason is one it wrote words for, and nothing otherwise. */
  readonly said: string | undefined;

  constructor(record: FailureRecord, cause: unknown, said?: string) {
    const named = REASONS[record.reason] ?? `reason ${record.reason}`;
    super(`the call ended: ${named}${said === undefined ? "" : `: ${said}`}`, { cause });
    this.reason = record.reason;
    this.descriptor = record.descriptor;
    this.aux0 = record.aux0;
    this.aux1 = record.aux1;
    this.said = said;
  }
}

/**
 * A call that ended because a function supplied for a behavior answered something that is not a
 * value of the type the behavior declares: a field missing, the wrong kind of JSON, or a value one
 * of the type's rules says nothing may be. The fault is the supplied function's and not the
 * caller's, so this is thrown rather than answered as the call's issues; the issues say where in
 * what it answered each thing is wrong.
 */
export class InvalidSuppliedAnswer extends Ended {
  /** The behavior whose function answered, by the name it was supplied under. */
  readonly behavior: string;
  /** What is wrong with the answer, at paths from its root. */
  readonly issues: Issues;

  constructor(record: FailureRecord, behavior: string, issues: Issues, cause: unknown) {
    super(record, cause);
    this.name = "InvalidSuppliedAnswer";
    this.message = `${behavior} answered something other than the type it declares: `
      + issues.list.map((issue) => `${issue.path.isRoot ? "(root)" : issue.path.toString()} ${issue.code}`).join(", ");
    this.behavior = behavior;
    this.issues = issues;
  }
}

/**
 * Loads a compiled Souther program.
 *
 * Everything a call needs is made sure of here, so that a program, once loaded, is one each of its
 * behaviors can be called on: refused where its surface or its runtime is of a version this does
 * not read, where `fingerprint` is given and its surface is not the one a binding was generated
 * from, where it imports anything but the one function this glue hands it, where a behavior it
 * reaches out for has no function supplied for it, and where it lacks something this glue calls.
 * What is supplied is checked before the module is instantiated, since instantiating it runs it.
 *
 * @param source where the module is
 * @param supplied what answers each behavior the program reaches out for, taken as it is now: a
 *   function put under a name afterwards is not the one the program calls
 * @param fingerprint what a binding was generated from, which the module's surface must be. Only a
 *   binding has one, so where it is given, what is supplied is the binding's, typed by it: each
 *   function's answer is written by its type, as a typed call's argument is. Where it is not, an
 *   answer is handed over as Raoh reads it, for the model to judge.
 */
export async function load(
  source: Source,
  supplied: Supplied = {},
  fingerprint?: string,
): Promise<Program> {
  const module = await WebAssembly.compile(await asBytes(source));
  const [surface, held] = surfaceOf(module);
  if (fingerprint !== undefined) {
    const of = await fingerprintOf(held);
    if (of !== fingerprint) {
      const before = await representationBefore(held, fingerprint);
      throw new Error(before === undefined
        ? `this module's surface is not the one the binding was generated from: ${of}, where the binding says ${fingerprint}`
        : `the binding was generated for values represented as @souther-lang/wasm represented them before `
          + `(representation ${before}), and this package represents them as representation ${REPRESENTATION}: `
          + `generate the binding again`);
    }
  }
  const imported = WebAssembly.Module.imports(module)
    .filter((each) => !(each.module === HOST_CALL.module && each.name === HOST_CALL.name && each.kind === "function"))
    .map((each) => `${each.module}.${each.name} (${each.kind})`);
  if (imported.length > 0) {
    throw new Error(`this module imports what this glue, which calls ABI ${READS.abi}, does not hand it: `
      + imported.join(", "));
  }
  const crossings = answering(surface, supplied);
  const values = new Values(surface);
  // The module is handed what it reaches out through before there is a memory to read what it asks
  // from: one reaching out while it is instantiated is told so, and not answered from nothing.
  let reach: ((ordinal: number, at: number, length: number) => bigint) | undefined;
  const instance = await WebAssembly.instantiate(module, {
    [HOST_CALL.module]: {
      [HOST_CALL.name]: (ordinal: number, at: number, length: number) => {
        if (reach === undefined) {
          throw new Error("this program reached out while it was being instantiated, before anything could answer");
        }
        return reach(ordinal, at, length);
      },
    },
  });
  const abi = (instance.exports.__souther_abi_version as (() => number) | undefined)?.();
  if (abi !== READS.abi) {
    throw new Error(`this module's runtime is ABI ${abi}, and this glue calls ABI ${READS.abi}`);
  }
  const exports = exported(instance, surface);
  const typed = fingerprint !== undefined;
  reach = (ordinal, at, length) => reachOut(crossings, values, typed, exports, ordinal, at, length);
  return new Program(exports, surface, values);
}

/** What the module imports: the one function it reaches out through, under the name it imports it by. */
const HOST_CALL = { module: "souther", name: "host_call" } as const;

/**
 * What answers each behavior a program reaches out for, by the number it reaches out under.
 *
 * Taken from `supplied` once, and refused where something other than a function is under a name,
 * naming every one: a program that would find out on a call is not made. A call out carries a number
 * and not a name, and the surface says which behavior each is: by its module and its name, since one
 * its module keeps is reached out for all the same and is exported as nothing.
 */
function answering(surface: Surface, supplied: Supplied): ReadonlyMap<number, Crossing> {
  const crossings = new Map<number, Crossing>();
  const unanswered: string[] = [];
  for (const { named, behavior } of reachedFor(surface)) {
    const answer: unknown = supplied[named];
    if (typeof answer === "function") {
      crossings.set(behavior.reachOut as number, { named, behavior, answer: answer as Crossing["answer"] });
    } else {
      unanswered.push(named);
    }
  }
  if (unanswered.length > 0) {
    throw new Error(`this program reaches out for what no function was supplied for: ${unanswered.join(", ")}`);
  }
  return crossings;
}

/** Each behavior a program reaches out for, and the name it is supplied under. */
function reachedFor(surface: Surface): { readonly named: string; readonly behavior: Behavior }[] {
  return surface.modules.flatMap((module) => module.behaviors
    .filter((behavior) => behavior.reachOut !== undefined)
    .map((behavior) => ({ named: `${module.name}.${behavior.name}`, behavior })));
}

/**
 * What the instance exports, refused where it lacks something this glue calls: what the runtime
 * gives every module, and each behavior the surface says is exported. Each is named, as what it
 * should have been, so a module missing one is refused when it is loaded and not on the call that
 * first reaches for it.
 */
function exported(instance: WebAssembly.Instance, surface: Surface): Exports {
  const held = instance.exports;
  const behaviors = surface.modules.flatMap((module) => module.behaviors)
    .filter((behavior) => behavior.export !== undefined)
    .map((behavior) => [behavior.export as string, "function"] as const);
  const lacking = [...Object.entries(RUNTIME), ...behaviors]
    .filter(([name, kind]) => !isA(held[name], kind))
    .map(([name, kind]) => `${name} (${kind})`);
  if (lacking.length > 0) {
    throw new Error(`this module does not export what this glue calls: ${lacking.join(", ")}`);
  }
  return held as unknown as Exports;
}

/** What an export of the module is, as far as this glue calls it: a function, or the memory. */
type Kind = "function" | "memory";

function isA(value: WebAssembly.ExportValue | undefined, kind: Kind): boolean {
  return kind === "function" ? typeof value === "function" : value instanceof WebAssembly.Memory;
}

/**
 * What identifies what a binding is written from: the SHA-256, as hex, of the surface the module
 * carries and of how this package represents its values ({@link REPRESENTATION}).
 *
 * Two modules whose surfaces differ by anything a binding was written from have different ones, and
 * so do two packages that represent a value differently: a binding generated from one refuses the
 * other rather than calling it with the numbers and the shapes of the first, or handing a page
 * values its types do not describe. A binding written for the first representation was written from
 * the surface alone, and its fingerprint is the surface's.
 */
export async function fingerprintOf(surface: Uint8Array<ArrayBuffer>, representation = REPRESENTATION):
  Promise<string> {
  const said = representation === 1 ? new Uint8Array() : encoder.encode(`representation ${representation}\n`);
  const written = new Uint8Array(said.length + surface.length);
  written.set(said);
  written.set(surface, said.length);
  const digest = new Uint8Array(await crypto.subtle.digest("SHA-256", written));
  return Array.from(digest, (byte) => byte.toString(16).padStart(2, "0")).join("");
}

/** The representation a binding carrying `fingerprint` was written for, of the ones before this package's. */
async function representationBefore(surface: Uint8Array<ArrayBuffer>, fingerprint: string): Promise<number | undefined> {
  for (let representation = 1; representation < REPRESENTATION; representation++) {
    if (await fingerprintOf(surface, representation) === fingerprint) {
      return representation;
    }
  }
  return undefined;
}

async function asBytes(source: Source): Promise<BufferSource> {
  if (source instanceof ArrayBuffer || ArrayBuffer.isView(source)) {
    return source as BufferSource;
  }
  const response = source instanceof Response ? source : await fetch(source);
  return response.arrayBuffer();
}

/**
 * What the module offers a caller, and the bytes it was carried as.
 *
 * In the module and not beside it: a caller holding the module holds this, and there is no second
 * file to be handed the wrong one of.
 */
export function surfaceOf(module: WebAssembly.Module): [Surface, Uint8Array<ArrayBuffer>] {
  const held = WebAssembly.Module.customSections(module, SURFACE);
  if (held.length !== 1) {
    throw new Error(`this module carries ${held.length} ${SURFACE} sections, and the glue reads one`);
  }
  const bytes = new Uint8Array(held[0]);
  // Frozen all the way down: what a program reads of its surface when it is made, what it offers
  // and how its values are read, holds for as long as the program does, so no one holding the
  // surface can make it say something else.
  const surface = JSON.parse(decoder.decode(bytes),
    (_key, value: unknown) => typeof value === "object" && value !== null ? Object.freeze(value) : value) as Surface;
  if (surface.version !== READS.surface) {
    throw new Error(`this module's surface is version ${surface.version}, and this glue reads `
      + `version ${READS.surface}`);
  }
  return [surface, bytes];
}

/** What the runtime exports in every module, which this glue calls. */
interface Runtime {
  readonly memory: WebAssembly.Memory;
  readonly __ronto_alloc: (length: number) => number;
  readonly __ronto_alloc_mark: () => number;
  readonly __ronto_alloc_reset: (mark: number) => void;
  readonly __souther_abi_version: () => number;
  readonly __souther_failure_addr: () => number;
  readonly __souther_failure_generation: () => number;
  readonly __souther_decode: (number: number, at: number, length: number) => [number, number];
}

/** What each export of the runtime is, by its name: one for each the glue calls, and no other. */
const RUNTIME = {
  memory: "memory",
  __ronto_alloc: "function",
  __ronto_alloc_mark: "function",
  __ronto_alloc_reset: "function",
  __souther_abi_version: "function",
  __souther_failure_addr: "function",
  __souther_failure_generation: "function",
  __souther_decode: "function",
} as const satisfies { readonly [name in keyof Runtime]: Kind };

type Exports = Runtime & { readonly [behavior: string]: unknown };

/** A behavior a program reaches out for: what it is called, what it is, and what answers it. */
interface Crossing {
  readonly named: string;
  readonly behavior: Behavior;
  readonly answer: (...args: never[]) => unknown;
}

/**
 * A loaded program, whose behaviors are called by name.
 *
 * Made by {@link load} and nothing else, which is why the package exports it as a type: a program is
 * not made before everything a call needs has been made sure of.
 */
class Program {
  readonly #exports: Exports;
  readonly #surface: Surface;
  readonly #decodable: ReadonlyMap<string, number>;
  readonly #values: Values;
  /** Each behavior a caller calls, by what it is exported as. */
  readonly #offered: ReadonlyMap<string, Behavior>;
  /**
   * The generation of the last failure record a call was told it ended with.
   *
   * A record is one per instance and not one per call, and a supplied function may call this
   * program again while the call that reached out waits on it. The call that ends always reads the
   * record first, since its frames are the innermost, so a generation once told is not any other
   * call's ending: not that of a call whose supplied function caught it and threw something of its
   * own, nor that of one that went on and trapped in wasm. Each is told once, here.
   */
  #told: number;

  constructor(exports: Exports, surface: Surface, values: Values) {
    this.#exports = exports;
    this.#told = exports.__souther_failure_generation();
    this.#offered = new Map(surface.modules
      .flatMap((module) => module.behaviors)
      .filter((behavior) => behavior.export !== undefined)
      .map((behavior) => [behavior.export as string, behavior]));
    this.#values = values;
    this.#surface = surface;
    // Resolved once, by name: the numbers are this module's, and only its own surface says which
    // type each one is.
    this.#decodable = new Map(surface.declarations
      .filter((declared) => declared.decode !== undefined)
      .map((declared) => [`${declared.module}.${declared.name}`, declared.decode as number]));
  }

  /** What this program offers a caller, as the module says it. */
  get surface(): Surface {
    return this.#surface;
  }

  /** What this program offers, which is one name per behavior the model declares. */
  get behaviors(): string[] {
    return Object.keys(this.#exports).filter((name) => name.includes("."));
  }

  /** What this program reaches out for, which is what has to be supplied to load it. */
  get reachesOutFor(): string[] {
    return reachedFor(this.#surface).map((each) => each.named);
  }

  /**
   * The first byte of this memory the module has not handed out: where it was before any call and
   * where it is after every one of them.
   */
  arenaTop(): number {
    return this.#exports.__ronto_alloc_mark();
  }

  /**
   * Calls a behavior with arguments nothing typed, which the model judges: each is handed over as
   * Raoh reads it, every member it holds included, and the model says what is wrong with it.
   *
   * @param behavior the name the model declares it under, module and all
   * @param args the call's arguments, in the order the behavior declares them
   */
  call<T = unknown>(behavior: string, args: readonly unknown[]): Reading<T> {
    return this.#called<T>(behavior, () => args);
  }

  /**
   * Calls a behavior with values of the types a binding declares for its parameters, which is how
   * a binding calls it: each is written by its type, as TypeScript reads a value of it, a record as
   * the fields its type declares, a getter's included, and a map as what iterating it gives,
   * whatever class implements `ReadonlyMap`.
   *
   * @param behavior the name the model declares it under, module and all
   * @param args the call's arguments, in the order the behavior declares them
   */
  callTyped<T = unknown>(behavior: string, args: readonly unknown[]): Reading<T> {
    return this.#called<T>(behavior, (parameters) => args.map((each, at) => {
      const parameter = parameters[at];
      return parameter === undefined ? each : this.#values.written(parameter.type, each);
    }));
  }

  #called<T>(behavior: string, handed: (parameters: Behavior["parameters"]) => readonly unknown[]): Reading<T> {
    const reach = this.#exports[behavior] as ((at: number, length: number) => [number, number])
      | undefined;
    const offered = this.#offered.get(behavior);
    if (reach === undefined || offered === undefined) {
      throw new Error(`${behavior} is not a behavior this program offers`);
    }
    return this.#crossed(handed(offered.parameters), reach, offered.answers) as Reading<T>;
  }

  /**
   * Reads a value as a type the program publishes, on its own and not as a behavior's argument:
   * what a form checks one field against before there is a whole call to make. The type's rules
   * run, as they do for an argument.
   *
   * @param type the type, module and all: `cart.Sku`
   */
  decode<T = unknown>(type: string, value: unknown): Reading<T> {
    return this.decoder<T>(type).decode(value);
  }

  /**
   * A type the program publishes, as a Raoh decoder: what a page combines with decoders of its own,
   * so that `object(field("sku", decoder))` reads the field as the model's type, its rules
   * included, and says what is wrong with it at the field's path. An absent value is read as
   * `null`, which a module reads as it reads a member that is not there.
   *
   * @param type the type, module and all: `cart.Sku`
   */
  decoder<T = unknown>(type: string): Decoder<T> {
    return this.#reading<T>(type, (input) => input);
  }

  /**
   * A type the program publishes, as a Raoh decoder of what a form gives: the same reading as
   * {@link decoder}, of a value whose numbers and yes-or-nos may be the text typed for them. Text
   * that spells a JSON number where the type has a number is read as that number, and `"true"` and
   * `"false"` where it has a yes or no as those: what the text spells decides it. Any other text is
   * handed over as it was typed, the empty string included, and the model says what is wrong with
   * it at its path. A page that means an empty box to be nothing says so with
   * {@link FormDecoder.emptyAsNothing}.
   *
   * @param type the type, module and all: `cart.Cart`
   */
  formDecoder<T = unknown>(type: string): FormDecoder<T> {
    return this.#form<T>(type, false);
  }

  #form<T>(type: string, emptyAsNothing: boolean): FormDecoder<T> {
    const shape = this.#shapeOf(type);
    return new FormDecoder<T>(this.#read<T>(type, (input) => this.#values.formed(shape, input, emptyAsNothing)),
      (chosen) => this.#form<T>(type, chosen));
  }

  #reading<T>(type: string, given: (input: unknown) => unknown): Decoder<T> {
    return new ModuleDecoder<T>(this.#read<T>(type, given));
  }

  /** How a value of `type` is read: what `given` makes of it, handed to the module. */
  #read<T>(type: string, given: (input: unknown) => unknown): (input: unknown) => Reading<T> {
    const number = this.#decodable.get(type);
    if (number === undefined) {
      throw new Error(`${type} is not a type this program offers to read`);
    }
    const shape = this.#shapeOf(type);
    return (input) =>
      this.#crossed(input === undefined ? null : given(input),
        (at, length) => this.#exports.__souther_decode(number, at, length), shape) as Reading<T>;
  }

  /** The shape a type the program declares is written as: the type itself, by its module and name. */
  #shapeOf(type: string): Shape {
    const at = type.lastIndexOf(".");
    return { is: "declared", module: type.slice(0, at), name: type.slice(at + 1) };
  }

  /**
   * Hands `document` to `reach` as JSON in the module's memory, and reads what it answers.
   *
   * The document is written as Raoh writes the input model, so a `bigint`, a `Decimal` or a number
   * read with Raoh's `parse` crosses as its digits and an object's members keep their order. What
   * comes back is read as Raoh reads JSON, so none of it is rounded: the value, read as `answers`
   * says it is, or the issues.
   */
  #crossed(document: unknown, reach: (at: number, length: number) => [number, number], answers: Shape):
    Result<unknown> {
    const exports = this.#exports;
    const mark = exports.__ronto_alloc_mark();
    let answered: Result<unknown>;
    try {
      const written = encoder.encode(stringify(document));
      const at = exports.__ronto_alloc(written.length) >>> 0;
      // After the allocation and not before: growing the memory replaces the buffer, and a view
      // made over the old one writes where nothing will read.
      this.#bytes().set(written, at);
      const [pointer, length] = reach(at, written.length);
      const answer = parse(textIn(exports.memory, pointer, length));
      if (!(answer instanceof Map)) {
        throw new Error("the module answered something other than an object");
      }
      answered = answer.has("issues") ? failed(issuesIn(answer)) : { value: this.#values.read(answers, answer.get("value")) };
    } catch (trapped) {
      const why = this.#whyItEnded(trapped);
      this.#reset(mark);
      throw why;
    }
    this.#reset(mark);
    return answered;
  }

  /**
   * Gives the arena back to `mark`, once what the call answered has been read out of it.
   *
   * What the call came to stands whatever the reset does: an answer already read is the call's
   * answer, and why a call ended is why it ended. A reset that ends is told nowhere else, so its own
   * record is marked told here, and is never taken for the ending of a later call.
   */
  #reset(mark: number): void {
    try {
      this.#exports.__ronto_alloc_reset(mark);
    } catch (trapped) {
      this.#whyItEnded(trapped);
    }
  }

  #bytes(): Uint8Array {
    return new Uint8Array(this.#exports.memory.buffer);
  }

  /**
   * Why a call ended without a value. A Souther abort writes a record outside the arena and traps,
   * and the record carries a generation, so a trap with one already told (see {@link #told}) is not
   * a Souther abort of this call's: wasm's own, or what a supplied function threw, which goes on as
   * it was thrown.
   *
   * Describing never replaces what is described. A record that cannot be read leaves the trap as it
   * was thrown, and words a reason points at that cannot be read leave the reason with the record's
   * fields as they are.
   */
  #whyItEnded(trapped: unknown): unknown {
    let record: FailureRecord;
    try {
      const exports = this.#exports;
      const at = exports.__souther_failure_addr() >>> 0;
      const words = new DataView(exports.memory.buffer);
      const generation = words.getUint32(at + FAILURE.generation, true);
      if (generation === this.#told) {
        return trapped;
      }
      this.#told = generation;
      record = {
        reason: words.getUint32(at + FAILURE.reason, true),
        descriptor: words.getUint32(at + FAILURE.descriptor, true),
        aux0: words.getBigUint64(at + FAILURE.aux0, true),
        aux1: words.getBigUint64(at + FAILURE.aux1, true),
      };
    } catch {
      return trapped;
    }
    try {
      return this.#endingOf(record, trapped);
    } catch {
      return new Ended(record, trapped);
    }
  }

  /**
   * The ending a record says, with the words its reason points at: the reason a model wrote where
   * it said a position gets no value, in static memory at `aux0` for `aux1` bytes; and a supplied
   * function's name and what is wrong with its answer, each packed as where it is in the low half
   * and how long in the high, the name in static memory and the issues in the arena of the call
   * that ended, which the caller has not reset yet.
   */
  #endingOf(record: FailureRecord, trapped: unknown): Ended {
    const memory = this.#exports.memory;
    if (record.reason === UNREACHABLE_REACHED) {
      return new Ended(record, trapped, textIn(memory, Number(record.aux0), Number(record.aux1)));
    }
    if (record.reason === INVALID_HOST_ANSWER) {
      const behavior = textAt(memory, record.aux0);
      const issues = issuesIn(parse(textAt(memory, record.aux1)));
      return new InvalidSuppliedAnswer(record, behavior, issues, trapped);
    }
    return new Ended(record, trapped);
  }
}

/** The text a packed word points at: where it is in the low half, how long in the high. */
function textAt(memory: WebAssembly.Memory, packed: bigint): string {
  return textIn(memory, Number(packed & 0xffff_ffffn), Number(packed >> 32n));
}

/**
 * The text the module says is `length` bytes from `pointer`, refused where that is not in its
 * memory: a view past the end is cut short without a word, and what was read from it would be
 * another text than the one the module meant. Both are read as the unsigned words wasm has them.
 */
function textIn(memory: WebAssembly.Memory, pointer: number, length: number): string {
  const from = pointer >>> 0;
  const to = from + (length >>> 0);
  if (to > memory.buffer.byteLength) {
    throw new Error(`the module pointed at ${length >>> 0} bytes from ${from}, past the end of its `
      + `memory at ${memory.buffer.byteLength}`);
  }
  return decoder.decode(new Uint8Array(memory.buffer, from, to - from));
}

export type { Program };

/**
 * What the model reaches out for, answered by whoever loaded it.
 *
 * Answering is a call and not a promise. There is no stopping wasm in the middle and picking it up
 * again, so what a model reaches out for has to be something the page already has. What answers is
 * called as a function and not as anything's method, so `this` in it is `undefined`.
 *
 * What answers is called once, and its answer put in the module's arena, where the call that reached
 * out reads it: answered with where it is in the low half and how long in the high half.
 */
function reachOut(crossings: ReadonlyMap<number, Crossing>, values: Values, typed: boolean, exports: Runtime,
  ordinal: number, at: number, length: number): bigint {
  const crossing = crossings.get(ordinal);
  if (crossing === undefined) {
    throw new Error(`this program reached out under a number it does not name: ${ordinal}`);
  }
  // What is asked is read as the behavior's parameters are, as a value the module answers is.
  const written = parse(textIn(exports.memory, at, length));
  const parameters = crossing.behavior.parameters;
  if (!Array.isArray(written) || written.length !== parameters.length) {
    throw new Error(`${crossing.named} was asked something other than its ${parameters.length} arguments`);
  }
  const asked = written.map((each, place) => values.read(parameters[place]!.type, each)) as never[];
  // A binding's supplied function answers a value of the binding's types, written by its type as a
  // typed call's argument is; any other's is handed over as Raoh reads it, for the model to judge.
  const answered = Reflect.apply(crossing.answer, undefined, asked);
  const answer = encoder.encode(stringify(typed ? values.written(crossing.behavior.answers, answered) : answered));
  const into = exports.__ronto_alloc(answer.length) >>> 0;
  // Read after allocating: growing the memory leaves the buffer read before it detached.
  new Uint8Array(exports.memory.buffer).set(answer, into);
  return (BigInt(answer.length) << 32n) | BigInt(into);
}

/** A type a module publishes, read by the module: the issues it gives below where it is read. */
class ModuleDecoder<T> extends Decoder<T> {
  readonly #read: (input: unknown) => Reading<T>;

  constructor(read: (input: unknown) => Reading<T>) {
    super();
    this.#read = read;
  }

  decodeAt(input: unknown, path: Path): Reading<T> {
    const read = this.#read(input);
    return read.issues === undefined ? read : failed(read.issues.under(path));
  }
}

/**
 * A type a module publishes, read as a form gives it, with what a page chooses of how its form is
 * read beyond what the text spells.
 */
export class FormDecoder<T> extends ModuleDecoder<T> {
  readonly #chosen: (emptyAsNothing: boolean) => FormDecoder<T>;

  constructor(read: (input: unknown) => Reading<T>, chosen: (emptyAsNothing: boolean) => FormDecoder<T>) {
    super(read);
    this.#chosen = chosen;
  }

  /**
   * The same reading, an empty string where the type has an optional value read as nothing: what
   * an empty box means to a page that chooses it, where an optional String could otherwise hold the
   * empty string. An empty box where a value is required is still handed over as it is.
   */
  emptyAsNothing(): FormDecoder<T> {
    return this.#chosen(true);
  }
}
