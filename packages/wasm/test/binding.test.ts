// A binding is what a model offers, as TypeScript: a page written against it stops compiling when
// the model stops offering what the page reads, and a binding refuses a module it was not
// generated from.

import assert from "node:assert/strict";
import { execFile } from "node:child_process";
import { promisify } from "node:util";
import { mkdtempSync, writeFileSync } from "node:fs";
import { readFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { basename, join } from "node:path";
import { describe, it } from "node:test";
import { bindingFor } from "../src/generate.ts";
import { Decimal } from "@raoh/core";
import { contractOf, surfaceOf } from "../src/index.ts";
import { readSurface } from "../src/surface.ts";
import { compiled } from "./compiled.ts";

const RUNTIME = join(import.meta.dirname, "..", "src", "index.ts");
/** Raoh as the runtime imports it, so a page and the binding share one `Decoder`. */
const RAOH = join(import.meta.dirname, "..", "node_modules", "@raoh", "core", "dist", "index.js");
const TSC = join(import.meta.dirname, "..", "node_modules", ".bin", "tsc");

const MODEL = `module shop

data Sku = String
    invariant String.matches("[A-Z]{3}-[0-9]{4}", value)

data Line = { sku: Sku, quantity: Int, note: String? }

data Membership = Standard | Premium
data Standard
data Premium

data Priced = { total: Decimal }
data EmptyCart

behavior price : (lines: List<Line>, member: Membership) -> Priced | EmptyCart

let price (lines, member) = if List.length(lines) >= 1 then Priced { total = 1.00m } else EmptyCart

data Tally = { counts: Map<String, Int>, valueOf: String?, constructor: String? }

behavior kept : (tally: Tally) -> Tally

let kept (tally) = tally

behavior lined : (line: Line) -> Line

let lined (line) = line

behavior rate : (pair: String) -> Decimal

behavior doubled : (n: Decimal) -> Decimal

let doubled (n) = n + n

behavior converted : (n: Decimal) -> Decimal
    depends on rate

let converted (n, rate) = n * rate("USD")
`;

/** A page reading what the model offers. */
const PAGE = `import { Decimal } from ${JSON.stringify(RAOH)};
import { load, type shop$Line as Line } from "./binding.ts";

export async function priced(bytes: Uint8Array): Promise<string> {
  const shop = await load(bytes, { "shop.rate": (pair: string) => Decimal.of(pair === "USD" ? 150 : 1) });
  const line: Line = { sku: "ABC-1234", quantity: 1n, note: null };
  const answer = shop.modules.shop.price([line], "Premium");
  if (answer.issues !== undefined) {
    return answer.issues.list.map((issue) => issue.code).join();
  }
  if (answer.value.type === "Priced") {
    return String(answer.value.total);
  }
  const read = shop.decode.shop.Sku.decode("nope");
  return read.issues === undefined ? read.value : "not a code";
}
`;

const run = promisify(execFile);

/** A page and the binding beside it, in a directory of their own, and the module it was written for. */
interface Written {
  readonly at: string;
  readonly bytes: Uint8Array<ArrayBuffer>;
}

/**
 * Every page the tests here write, each written when the tests are declared, so that one `tsc`
 * checks them all: what checking costs is a compiler started, not a page read.
 */
const written: Promise<Written>[] = [];

/**
 * `page` beside the binding generated from the module compiled from `model` (compiled once for
 * every page written against it), the surface as `surfaced` writes it where a test asks of the
 * generator alone what it writes of another model.
 */
function writing(model: string | readonly string[], page = PAGE, surfaced = (json: string) => json): Promise<Written> {
  assert.equal(said, undefined, "a page is written when the tests are declared, before tsc is run");
  const made = (async () => {
    const { bytes } = await compiled(model);
    const at = mkdtempSync(join(tmpdir(), "souther-binding-"));
    const [surface, held] = surfaceOf(await WebAssembly.compile(bytes));
    writeFileSync(join(at, "binding.ts"),
      bindingFor(readSurface(new TextEncoder().encode(surfaced(JSON.stringify(surface)))), await contractOf(held), RUNTIME));
    writeFileSync(join(at, "page.ts"), page);
    return { at, bytes };
  })();
  // What failed is said by each test that awaits it, and not first as a rejection no one handled.
  made.catch(() => {});
  written.push(made);
  return made;
}

let said: Promise<Map<string, string>> | undefined;

/** What `tsc` says of the page written in `at` and its binding, strict, or nothing where they compile. */
async function checked(at: string): Promise<string> {
  said ??= Promise.all(written).then((all) => checking(all.map((each) => each.at)));
  return (await said).get(basename(at)) ?? "";
}

/** What `tsc`, run once over every page, says of each, by the name of the directory it is in. */
async function checking(directories: readonly string[]): Promise<Map<string, string>> {
  let out = "";
  try {
    await run(TSC, ["--noEmit", "--strict", "--target", "es2024", "--module", "nodenext",
      "--moduleResolution", "nodenext", "--allowImportingTsExtensions", "--lib", "esnext,dom",
      "--types", "node", "--skipLibCheck", ...directories.map((at) => join(at, "page.ts"))]);
  } catch (refused) {
    const { stdout, stderr } = refused as { stdout: string; stderr: string };
    out = stdout + stderr;
  }
  // A diagnostic begins with the file it is about, and a line under it that begins with a space
  // goes on saying it.
  const by = new Map<string, string>();
  let about: string | undefined;
  for (const line of out.split("\n").filter((each) => each !== "")) {
    if (!line.startsWith(" ")) {
      about = directories.map((at) => basename(at)).find((name) => line.includes(`${name}/`));
      assert.ok(about, `tsc said something of no page: ${line}`);
    }
    by.set(about!, (by.get(about!) ?? "") + line + "\n");
  }
  return by;
}

// The tests only read the modules and pages they share, so they run side by side: what they cost is
// a compiler started for each model and one tsc for every page, mostly waiting.
describe("a binding", { concurrency: true }, () => {
  const shop = writing(MODEL);

  it("compiles a page that reads what the model offers", async () => {
    const { at } = await shop;
    assert.equal(await checked(at), "");
  });

  // What is renamed is asked of the generator alone: the binding it writes of a surface that says
  // another name, the module it was compiled from aside.
  const renamedField = writing(MODEL, PAGE, (json) => json.replaceAll('"total"', '"amount"'));
  const renamedCase = writing(MODEL, PAGE, (json) => json.replaceAll('"Premium"', '"Gold"'));

  it("stops a page compiling where a field it reads is renamed in the model", async () => {
    assert.match(await checked((await renamedField).at), /total/);
  });

  it("stops a page compiling where a case it names is renamed in the model", async () => {
    assert.match(await checked((await renamedCase).at), /"Premium"/);
  });

  it("calls the module it was generated from, and answers what the model says", async () => {
    const { at, bytes } = await shop;
    const page = await import(join(at, "page.ts"));
    assert.equal(await page.priced(bytes), "1");
  });

  // What a module keeps is not the caller's to call, whoever answers it; one kept and answered
  // outside is still the host's to supply, since the program cannot run without it.
  const KEEPING = `module rates exposing ( spread )

behavior today : (pair: String) -> Int

behavior lowered : (n: Int) -> Int

let lowered (n) = n - 1

behavior spread : (pair: String) -> Int
    depends on today

let spread (pair, today) = lowered(today(pair))
`;

  // What the host answers and the module publishes is both: the host's to supply and the caller's
  // to call, through the module, which refuses what is not the model's before the host is asked.
  const STORING = `module store exposing ( Title, Row, storeRow )

data Title = String
    invariant String.length(value) >= 1

data Row = { id: Int, title: Title }

behavior storeRow : (title: Title) -> Row

behavior stamp : () -> Int
`;

  // One program of both modules, so what it reaches out for is every one of theirs.
  const SUPPLIED = `{ "rates.today": (pair: string) => (pair === "USDJPY" ? 150n : 0n),
    "store.storeRow": (title: string) => ({ id: 1n, title }), "store.stamp": () => 0n }`;

  const spreading = writing([KEEPING, STORING], `import { load } from "./binding.ts";

export async function spread(bytes: Uint8Array): Promise<unknown> {
  const rates = await load(bytes, ${SUPPLIED});
  return rates.modules.rates.spread("USDJPY").value;
}
`);

  it("offers what a module publishes and asks for what it keeps and reaches out for", async () => {
    const { at, bytes } = await spreading;
    assert.equal(await checked(at), "");
    const page = await import(join(at, "page.ts"));
    assert.equal(await page.spread(bytes), 149n);
  });

  const lowering = writing([KEEPING, STORING], `import { load } from "./binding.ts";

export async function lowered(bytes: Uint8Array): Promise<unknown> {
  const rates = await load(bytes, ${SUPPLIED});
  return rates.modules.rates.lowered(1n);
}
`);

  it("stops a page compiling where it calls what a module keeps", async () => {
    assert.match(await checked((await lowering).at), /lowered/);
  });

  // What the module keeps is not offered, whoever answers it: the page compiles only where
  // calling it is refused, which is asked of the same tsc as the rest of the page.
  const storing = writing([KEEPING, STORING], `import { load, type store$Row as Row } from "./binding.ts";

export async function stored(bytes: Uint8Array): Promise<[Row | string[], Row | string[], number]> {
  let asked = 0;
  const store = await load(bytes, {
    "rates.today": () => 0n,
    "store.storeRow": (title: string) => { asked += 1; return { id: 1n, title }; },
    "store.stamp": () => 0n,
  });
  const [kept, refused] = [store.modules.store.storeRow("milk"), store.modules.store.storeRow("")];
  const read = (answer: typeof kept) =>
    answer.issues === undefined ? answer.value : answer.issues.list.map((issue) => issue.code);
  return [read(kept), read(refused), asked];
}

export async function stamped(bytes: Uint8Array): Promise<unknown> {
  const store = await load(bytes, ${SUPPLIED});
  // @ts-expect-error stamp is kept by its module
  return store.modules.store.stamp();
}
`);

  it("offers what a module publishes and the host answers, and asks the host only for what passes", async () => {
    const { at, bytes } = await storing;
    assert.equal(await checked(at), "");
    const page = await import(join(at, "page.ts"));
    assert.deepEqual(await page.stored(bytes), [{ id: 1n, title: "milk" }, ["too_short"], 1]);
  });

  // An Int crosses as a bigint and a Decimal as Raoh's Decimal, both ways: what the model answers
  // is handed over again as the number it is, however wide.
  const twice = writing(MODEL, `import { Decimal } from ${JSON.stringify(RAOH)};
import { load } from "./binding.ts";

export async function twice(bytes: Uint8Array): Promise<string[]> {
  const shop = await load(bytes, { "shop.rate": () => Decimal.parse("1.000000000000000000001")! });
  const once = shop.modules.shop.doubled(Decimal.parse("12345678901234567890.5")!);
  if (once.issues !== undefined) {
    return once.issues.list.map((issue) => issue.code);
  }
  const again = shop.modules.shop.doubled(once.value);
  const converted = shop.modules.shop.converted(Decimal.of(3));
  return [again, converted].map((read) =>
    read.issues === undefined ? read.value.toString() : read.issues.list.map((issue) => issue.code).join());
}
`);

  it("hands a Decimal it was handed back over again as the number it is", async () => {
    const { at, bytes } = await twice;
    assert.equal(await checked(at), "");
    const page = await import(join(at, "page.ts"));
    assert.deepEqual(await page.twice(bytes),
      ["49382715604938271562", "3.000000000000000000003"]);
  });

  // A number written with a power of ten however large is read as written and never raised to:
  // what it costs to read is its text, and not a number of a billion digits.
  const tiny = writing(MODEL, `import { Decimal } from ${JSON.stringify(RAOH)};
import { load } from "./binding.ts";

export async function tiny(bytes: Uint8Array): Promise<string> {
  const shop = await load(bytes, { "shop.rate": () => Decimal.of(1) });
  const read = shop.modules.shop.doubled(Decimal.parse("1e-1000000000")!);
  return read.issues === undefined ? read.value.toString() : read.issues.list.map((it) => it.code).join();
}
`);

  it("reads a Decimal written with a vast power of ten as the number it is", async () => {
    const { at, bytes } = await tiny;
    const page = await import(join(at, "page.ts"));
    const started = performance.now();
    assert.match(await page.tiny(bytes), /^2(\.0*)?E-1000000000$/);
    assert.ok(performance.now() - started < 1000, "read without raising ten to the power");
  });

  // What a form gives is text in every box. Read as a form gives it, text that spells the number,
  // the yes or no, or the nothing the type has there is read as that, and any other text is handed
  // over as typed, for the model to say what is wrong with it where it is.
  const typed = writing(MODEL, `import { load } from "./binding.ts";

export async function typed(bytes: Uint8Array): Promise<unknown[]> {
  const shop = await load(bytes, { "shop.rate": () => { throw new Error("not asked"); } });
  const form = shop.form.shop;
  return [
    form.Line.decode({ sku: "ABC-1234", quantity: "2", note: "" }).value,
    form.Line.emptyAsNothing().decode({ sku: "ABC-1234", quantity: "2", note: "" }).value,
    form.Line.emptyAsNothing().decode({ sku: "ABC-1234", quantity: "" }).issues?.list.map((issue) => [issue.path.toString(), issue.code]),
    form.Line.decode({ sku: "ABC-1234", quantity: "2", note: "gift" }).value,
    form.Priced.decode({ total: "1.50" }).value?.total.toString(),
    form.Line.decode({ sku: "ABC-1234", quantity: 3n }).value,
    form.Line.decode({ sku: "bad", quantity: "two" }).issues?.list.map((issue) => [issue.path.toString(), issue.code]),
    form.Line.decode({ sku: "ABC-1234", quantity: " 2" }).issues?.list.map((issue) => [issue.path.toString(), issue.code]),
    form.Line.decode({ sku: "ABC-1234", quantity: "" }).issues?.list.map((issue) => [issue.path.toString(), issue.code]),
    shop.decode.shop.Line.decode({ sku: "ABC-1234", quantity: "2" }).issues?.list.map((issue) => issue.code),
  ];
}
`);

  it("reads what a form gives as the text spells it, and leaves the rest to the model and the page", async () => {
    const { at, bytes } = await typed;
    assert.equal(await checked(at), "");
    const page = await import(join(at, "page.ts"));
    assert.deepEqual(await page.typed(bytes), [
      // An optional String holds the empty string, and an empty box is that unless the page says
      // otherwise.
      { sku: "ABC-1234", quantity: 2n, note: "" },
      { sku: "ABC-1234", quantity: 2n, note: null },
      // An empty box where a value is required is handed over as it is, whatever the page chose.
      [["/quantity", "type_mismatch"]],
      { sku: "ABC-1234", quantity: 2n, note: "gift" },
      // The model writes a Decimal in the fewest places that hold it.
      "1.5",
      { sku: "ABC-1234", quantity: 3n, note: null },
      [["/sku", "invalid_format"], ["/quantity", "type_mismatch"]],
      // Text is read as the number it spells, and nothing is trimmed for it.
      [["/quantity", "type_mismatch"]],
      // An empty box where a value is required is no number, and the model says so.
      [["/quantity", "type_mismatch"]],
      // Read as a value and not as a form gives it, text is not a number.
      ["type_mismatch"],
    ]);
  });

  // A type the model publishes is a Raoh decoder, so a page reads a form of its own with it as a
  // part: the model's rules run on the part, and what is wrong is said where the part is.
  const ordered = writing(MODEL, `import { Decimal, field, int, list, object } from ${JSON.stringify(RAOH)};
import { load } from "./binding.ts";

export async function ordered(bytes: Uint8Array): Promise<unknown> {
  const shop = await load(bytes, { "shop.rate": () => Decimal.of(1) });
  const order = object(
    field("sku", shop.decode.shop.Sku),
    field("lines", list(shop.decode.shop.Line)),
    field("count", int()),
  );
  const wrong = order.decode({ lines: [{ sku: "ABC-1234", quantity: 1 }, { sku: "bad", quantity: "two" }], count: "x" });
  const right = order.decode({ sku: "ABC-1234", lines: [{ sku: "ABC-1234", quantity: 1 }], count: 1 });
  return [wrong.issues?.list.map((issue) => [issue.path.toString(), issue.code]), right.value];
}
`);

  it("reads a type the model publishes as a part of a value a page decodes", async () => {
    const { at, bytes } = await ordered;
    assert.equal(await checked(at), "");
    const page = await import(join(at, "page.ts"));
    assert.deepEqual(await page.ordered(bytes), [
      [
        // A member that is not there is read by the module as it reads one that is not there.
        ["/sku", "required"],
        ["/lines/1/sku", "invalid_format"],
        ["/lines/1/quantity", "type_mismatch"],
        ["/count", "type_mismatch"],
      ],
      ["ABC-1234", [{ sku: "ABC-1234", quantity: 1n, note: null }], 1],
    ]);
  });

  // A record and a map a page holds are two kinds of object: a record holds every field its type
  // declares, whatever it is called, and a map is a Map, whatever its keys are. What a page holds
  // goes to the module and comes back as it was.
  const kept = writing(MODEL, `import { Decimal } from ${JSON.stringify(RAOH)};
import { load, type shop$Tally as Tally } from "./binding.ts";

export async function kept(bytes: Uint8Array): Promise<unknown> {
  const shop = await load(bytes, { "shop.rate": () => Decimal.of(1) });
  const given: Tally = { counts: new Map([["__proto__", 1n], ["constructor", 2n]]), valueOf: "v", constructor: null };
  const read = shop.modules.shop.kept(given).value!;
  const counts: ReadonlyMap<string, bigint> = read.counts;
  return [[...counts].sort(), counts.get("toString"), read.valueOf, read.constructor,
    Object.hasOwn(read, "constructor"), shop.modules.shop.kept(read).value];
}

/** A line whose note is what a getter answers, which meets the type as a field does. */
class Noted {
  readonly sku = "ABC-1234";
  readonly quantity = 1n;
  get note() {
    return "n";
  }
}

export async function noted(bytes: Uint8Array): Promise<unknown> {
  const shop = await load(bytes, { "shop.rate": () => Decimal.of(1) });
  return [shop.modules.shop.lined(new Noted()).value?.note, shop.decode.shop.Line.decode(new Noted()).value?.note];
}
`);

  // A value of the binding's types meets them by what reading it answers, so a field a getter
  // answers is handed to a behavior. A decoder's input is typed by no one and is read as Raoh reads
  // it, an object's own properties.
  it("hands a behavior a field a getter answers, and a decoder what the object holds", async () => {
    const { at, bytes } = await kept;
    const page = await import(join(at, "page.ts"));
    assert.deepEqual(await page.noted(bytes), ["n", null]);
  });

  it("hands a record and a map across and back as they were, whatever their names and keys", async () => {
    const { at, bytes } = await kept;
    assert.equal(await checked(at), "");
    const page = await import(join(at, "page.ts"));
    const [counts, missing, valueOf, constructor, own, again] = await page.kept(bytes);
    assert.deepEqual(counts, [["__proto__", 1n], ["constructor", 2n]]);
    assert.equal(missing, undefined);
    assert.equal(valueOf, "v");
    assert.equal(constructor, null);
    assert.equal(own, true);
    assert.deepStrictEqual(again,
      { counts: new Map([["__proto__", 1n], ["constructor", 2n]]), valueOf: "v", constructor: null });
  });

  // The type says what each holds, so a page reading a key a map may not hold has to say what it
  // does without one, and a page leaves no field out, whatever it is called. Each line is refused.
  const unkept = writing(MODEL, `import { type shop$Tally as Tally } from "./binding.ts";

declare const read: Tally;
export const count: bigint = read.counts.get("a");
export const counts: Tally = { counts: new Map(), valueOf: null };
export const named: Tally = { counts: new Map(), constructor: null };
export const keyed: Tally = { counts: { a: 1n }, valueOf: null, constructor: null };
`);

  it("stops a page compiling where it takes a key for held, leaves out a field, or hands an object as a map", async () => {
    const said = await checked((await unkept).at);
    assert.deepEqual(said.split("\n").filter((line) => /page\.ts\(\d+,\d+\)/.test(line))
      .map((line) => /page\.ts\((\d+),/.exec(line)![1]), ["4", "5", "6", "7"]);
    assert.match(said, /page\.ts\(4,14\): error TS2322: Type 'bigint \| undefined'/);
    assert.match(said, /page\.ts\(7,\d+\).*ReadonlyMap/);
  });

  const numbered = writing(MODEL, `import { Decimal } from ${JSON.stringify(RAOH)};
import { load } from "./binding.ts";

export async function doubled(bytes: Uint8Array): Promise<unknown> {
  const shop = await load(bytes, { "shop.rate": () => Decimal.of(1) });
  return [shop.modules.shop.doubled("123"), shop.modules.shop.doubled(123), shop.modules.shop.doubled({ rawJSON: "123" })];
}
`);

  it("stops a page compiling where it hands over a number as anything but the model's type", async () => {
    const said = await checked((await numbered).at);
    assert.match(said, /page\.ts\(6,\d+\).*'string' is not assignable/);
    assert.match(said, /page\.ts\(6,\d+\).*'number' is not assignable/);
    assert.match(said, /page\.ts\(6,\d+\).*'rawJSON' does not exist in type 'Decimal'/);
  });

  // 保険者番号 and 位置 are names TypeScript reads as they are. U+088F begins a Souther name and is a
  // letter to Node, but TypeScript's own table does not hold it.
  const CAREPLAN = `module careplan.共通

data 保険者番号 = String
data 性別 = 男性 | 女性
data 男性
data 女性
data 年月 = { 年: Int, 月: Int }
data \u088f型 = String
data \u088f = String
data \u0c5c = String
data a\u088f = String
data a_u088f_ = String

behavior 読む : (位置: Int, 番号: 保険者番号, 月: 年月) -> 性別

let 読む (位置, 番号, 月) = 男性

behavior 拒む : (\u088f: \u088f型, 位置: \u088f) -> Int

let 拒む (\u088f, 位置) = 1
`;

  // What the model names is the model's to name: a module called what the binding calls its own
  // parts, a type called what the runtime calls its types or what another type is written as once
  // its module is put before it, a parameter called what TypeScript reserves. One model for every
  // name asked of, since each model costs a compiler started.
  const NAMES = [`module a exposing ( X, Reading, Numeric, Program, Bound, Record, Promise, Readonly, souther )

data X = { n: Int }
data Reading = { n: Int }
data Numeric = Int
data Program = String
data Bound = { b: Bool }
data Record = { r: Int }
data Promise = { p: Int }
data Readonly = { q: Int }
data souther = { s: Int }
`, `module b exposing ( X )

data X = { m: Int }
`, `module c exposing ( AX )

data AX = { k: Int }
`, `module program exposing ( decode, modules )

import a ( X, Reading, Record )

behavior decode : (program: Int, function: Int, new: Int) -> Int

let decode (program, function, new) = program + function + new

behavior modules : (x: X, reading: Reading, record: Record) -> Int

let modules (x, reading, record) = x.n + reading.n + record.r
`, `module decode exposing ( program, load )

behavior program : (souther: Int) -> Int

let program (souther) = souther + 1

behavior load : (argument1: Int, FINGERPRINT: Int) -> Int

let load (argument1, FINGERPRINT) = argument1 + FINGERPRINT
`, CAREPLAN];

  const named = writing(NAMES, `import { load, type Bound, type a$Bound, type a$Promise, type a$Readonly, type a$Record, type a$X,
  type b$X, type c$AX } from "./binding.ts";

export async function all(bytes: Uint8Array): Promise<unknown[]> {
  const bound: Bound = await load(bytes);
  const x: a$X = { n: 1n };
  const flag: a$Bound = { b: true };
  const other: b$X = { m: 2n };
  const ax: c$AX = { k: 3n };
  // A type of the model's is called by its module and its name, so one called what the binding or
  // TypeScript calls something of its own is beside it and not in its place.
  const kept: [a$Record, a$Promise, a$Readonly] = [{ r: 3n }, { p: 4n }, { q: 5n }];
  return [
    bound.modules.decode.program(1n).value,
    bound.modules.decode.load(2n, 3n).value,
    bound.modules.program.decode(1n, 2n, 3n).value,
    bound.modules.program.modules(x, { n: 2n }, { r: 3n }).value,
    bound.decode.a.Bound.decode(flag).value,
    bound.decode.b.X.decode(other).value,
    bound.decode.c.AX.decode(ax).value,
    bound.decode.a.souther.decode({ s: 1n }).value,
    bound.decode.a.Record.decode(kept[0]).value,
  ];
}
`);

  it("writes whatever a model names without one name standing for another", async () => {
    const { at, bytes } = await named;
    assert.equal(await checked(at), "");
    const page = await import(join(at, "page.ts"));
    assert.deepEqual(await page.all(bytes),
      [2n, 5n, 6n, 6n, { b: true }, { m: 2n }, { k: 3n }, { s: 1n }, { r: 3n }]);
  });

  const careplan = writing(NAMES, `import { load, type careplan$共通$保険者番号 as 保険者番号, type careplan$共通$年月 as 年月 } from "./binding.ts";

export async function all(bytes: Uint8Array): Promise<unknown[]> {
  const bound = await load(bytes);
  const 番号: 保険者番号 = "A";
  const 月: 年月 = { "年": 2026n, "月": 1n };
  const m = bound.modules["careplan.共通"];
  return [m.読む(1n, 番号, 月).value, m.拒む("a", "b").value];
}
`);

  it("calls a type by its module and name, and writes what TypeScript refuses as one it reads", async () => {
    const { at, bytes } = await careplan;
    const binding = await readFile(join(at, "binding.ts"), "utf8");
    assert.match(binding, /export type careplan\$共通\$保険者番号 = string;/);
    // A name written as it is stays where a property or a comment says it, and is not an identifier.
    // A character TypeScript refuses is written as its code point, under a `_` that no name written as
    // it is begins with: so two of them are two names, and so is one and a name that looks like what is
    // written for it.
    assert.match(binding, /export type _careplan\$共通\$_u088f_型 = string;/);
    assert.match(binding, /export type _careplan\$共通\$_u088f_ = string;/);
    assert.match(binding, /export type _careplan\$共通\$_u0c5c_ = string;/);
    assert.match(binding, /export type _careplan\$共通\$a_u088f_ = string;/);
    assert.match(binding, /export type careplan\$共通\$a_u088f_ = string;/);
    // What a parameter is called is what a caller reads off the signature, and a page that passes
    // its arguments by position does not say it, so it is read here.
    assert.match(binding, /"読む"\(位置: bigint, 番号: careplan\$共通\$保険者番号, 月: careplan\$共通\$年月\)/);
    assert.match(binding, /"拒む"\(__u088f_: _careplan\$共通\$_u088f_型, 位置: _careplan\$共通\$_u088f_\)/);
    assert.equal(await checked(at), "");
    const page = await import(join(at, "page.ts"));
    assert.deepEqual(await page.all(bytes), ["男性", 1n]);
  });

  it("refuses a module it was not generated from", async () => {
    const [{ at }, other] = await Promise.all([shop, named]);
    const page = await import(join(at, "page.ts"));
    await assert.rejects(page.priced(other.bytes), /not the one the binding was generated from/);
  });
});
