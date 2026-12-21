// Why a call ended, told whole, and told instead of nothing else.
//
// What a call came to — an answer read, or the reason it ended — is what the caller is told,
// whatever happens after it: giving the arena back, or reading the words a reason points at. And
// what the module answers is read where it says only if that is in its memory.
//
// The modules here are written byte by byte, so each can do exactly the one thing a compiled module
// never does: answer past its memory, keep its failure record past it, or end in its reset.

import assert from "node:assert/strict";
import { describe, it } from "node:test";
import { Ended, load, ProtocolViolation, READS, UnreadableEnding } from "../src/index.ts";
import { compiled } from "./compiled.ts";

describe("a call that ended", () => {
  it("says every field of the record, and the words the model wrote where it wrote some", async () => {
    const { bytes } = await compiled(`module counting

behavior only : (x: Int) -> Int

let only (x) = if x > 0 then x else unreachable "a count is never under one"
`);
    const program = await load(bytes);
    let ended: unknown;
    try {
      program.call("counting.only", [0n]);
    } catch (thrown) {
      ended = thrown;
    }
    assert.ok(ended instanceof Ended, `ended with ${String(ended)}`);
    assert.equal(ended.reason, 9);
    assert.equal(ended.said, "a count is never under one");
    assert.equal(ended.aux1, BigInt(new TextEncoder().encode(ended.said).length));
    assert.equal(ended.descriptor, 0);
    assert.match(ended.message, /a count is never under one$/);
  });

  it("answers what the call answered, though giving the arena back ends", async () => {
    const program = await load(module({ behavior: ANSWERS_ONE, reset: ENDS_AS_A_BAD_MARK }));
    assert.deepEqual(program.call("m.b", []), { value: 1n });
  });

  it("throws what the call ended with, and never the reset's record, then or on a later call", async () => {
    const program = await load(module({ behavior: TRAPS, reset: ENDS_AS_A_BAD_MARK }));
    for (let call = 0; call < 2; call++) {
      assert.throws(() => program.call("m.b", []),
        (thrown) => thrown instanceof WebAssembly.RuntimeError && /divide by zero/.test(thrown.message));
    }
  });

  it("refuses an answer the module says lies past the end of its memory", async () => {
    const program = await load(module({ behavior: ANSWERS_PAST_MEMORY }));
    assert.throws(() => program.call("m.b", []), /past the end of its memory/);
  });

  // Where the module keeps its record is the module's to say, and one past its memory is no record
  // anything can read: that is the module's fault, said as one, with the trap kept as its cause.
  it("throws a protocol violation, the trap its cause, where the record is not in the memory", async () => {
    const program = await load(module({ behavior: TRAPS, failure: 0x7fff_fff0 }));
    assert.throws(() => program.call("m.b", []),
      (thrown) => thrown instanceof ProtocolViolation && /failure record is not in its memory/.test(thrown.message)
        && thrown.cause instanceof WebAssembly.RuntimeError && /divide by zero/.test(thrown.cause.message));
  });

  // A record that is there and says what no runtime says is not taken for an ending of any kind.
  it("throws what cannot be read of a record that is there, keeping the record and the trap", async () => {
    for (const [behavior, reason, said] of [
      [ENDS_FOR_NO_REASON, 99, /the reason 99 is none the runtime ends a call with$/],
      [ENDS_POINTING_PAST_WASM32, 9, /says where its words are as 4294967296, which no wasm32 memory holds$/],
    ] as const) {
      const program = await load(module({ behavior: [...behavior] }));
      assert.throws(() => program.call("m.b", []), (thrown) => thrown instanceof UnreadableEnding
        && said.test(thrown.message) && thrown.record.reason === reason
        && thrown.cause instanceof WebAssembly.RuntimeError);
    }
  });
});

// What a call answers is the module's to write and the glue's to read, once: an answer no runtime
// writes is a protocol violation, said where it is read, and never a value or issues a caller then
// has to doubt.
describe("an answer", () => {
  const ISSUE = "{\"path\":\"/a/0\",\"code\":\"c\",\"messageKey\":\"k\"";

  it("is read as the value or the issues the runtime writes", async () => {
    const valued = await load(module({ behavior: answering("{\"value\":-9223372036854775808}"),
      answer: "{\"value\":-9223372036854775808}" }));
    assert.deepEqual(valued.call("m.b", []), { value: -(2n ** 63n) });
    const written = `{"issues":[${ISSUE},"meta":{"duplicates":2,"share":1.50,"of":"x"},"message":"m"}]}`;
    const issued = (await load(module({ behavior: answering(written), answer: written }))).call("m.b", []);
    assert.ok(!("value" in issued));
    const [issue] = issued.issues.list;
    assert.equal(issue!.path.toString(), "/a/0");
    assert.deepEqual([issue!.code, issue!.messageKey, issue!.message()], ["c", "k", "m"]);
    assert.deepEqual(issue!.meta, { duplicates: 2n, share: issue!.meta.share, of: "x" });
    assert.equal(String(issue!.meta.share), "1.50");
    assert.doesNotThrow(() => JSON.stringify(issued.issues));
  });

  for (const [what, answer, said] of [
    ["is not UTF-8", [0x7b, 0xff, 0x7d], /which are not UTF-8$/],
    ["is not JSON", "{\"value\":1", /wrote what is not JSON/],
    ["holds a member twice", "{\"value\":1,\"value\":2}", /wrote what is not JSON/],
    ["is no object", "[1]", /something other than an object holding either its value or its issues$/],
    ["holds neither", "{}", /something other than an object holding either its value or its issues$/],
    ["holds both", `{"value":1,"issues":[${ISSUE}}]}`, /something other than an object holding either/],
    ["holds something else", "{\"answer\":1}", /an object holding "answer", where it holds either its value or its issues$/],
    ["holds a value of another type", "{\"value\":\"1\"}", /wrote "1" where an Int is$/],
    ["holds a number that is no integer", "{\"value\":1.0}", /wrote the number 1\.0 where an Int is$/],
    ["holds an integer past 64 bits", "{\"value\":9223372036854775808}", /9223372036854775808 where an Int is$/],
    ["holds no issue", "{\"issues\":[]}", /issues that are not a list of at least one$/],
    ["holds issues that are no list", "{\"issues\":{}}", /issues that are not a list of at least one$/],
    ["holds an issue of a member nobody writes", `{"issues":[${ISSUE},"at":1}]}`, /at/],
    ["holds an issue with no code", "{\"issues\":[{\"path\":\"\",\"messageKey\":\"k\"}]}", /code/],
    ["holds an issue at no path", "{\"issues\":[{\"path\":\"a\",\"code\":\"c\",\"messageKey\":\"k\"}]}",
      /is at "a", which is no path$/],
    ["holds an issue whose meta is no object", `{"issues":[${ISSUE},"meta":[1]}]}`, /meta/],
    ["holds an issue whose message is no text", `{"issues":[${ISSUE},"message":1}]}`, /message/],
  ] as const) {
    it(`is refused as a protocol violation where it ${what}`, async () => {
      const program = await load(module({ behavior: answering(answer), answer }));
      assert.throws(() => program.call("m.b", []), (thrown) => thrown instanceof ProtocolViolation
        && said.test(thrown.message), `${what}: ${String(answer)}`);
      // The arena is given back whatever was wrong with what was in it, so the next call is answered.
      assert.throws(() => program.call("m.b", []), ProtocolViolation);
    });
  }
});

const I32_CONST = 0x41;
const I32_STORE = [0x36, 0x02, 0x00];
const UNREACHABLE = 0x00;

/** The bytes of `answer`, as the data segment holds them. */
const bytesOf = (answer: string | readonly number[]): number[] =>
  typeof answer === "string" ? [...new TextEncoder().encode(answer)] : [...answer];

/** A behavior answering what `answer` is, where the data segment puts it. */
const answering = (answer: string | readonly number[]): number[] =>
  [I32_CONST, ...sleb(2048), I32_CONST, ...sleb(bytesOf(answer).length)];

/** A behavior answering `{"value":1}`, where the data segment put it. */
const ANSWERS_ONE = answering("{\"value\":1}");
/** A behavior answering sixteen bytes from an address the one page of memory does not reach. */
const ANSWERS_PAST_MEMORY = [I32_CONST, ...sleb(0x7fff_0000), I32_CONST, ...sleb(16)];
/**
 * A trap of wasm's own, with no record written: a division by zero, so that it is told apart from
 * the reset's `unreachable`.
 */
const TRAPS = [I32_CONST, 1, I32_CONST, 0, 0x6d, I32_CONST, 0];
/** A reset that writes a record, as one handed a mark the arena never gave out does, and traps. */
const ENDS_AS_A_BAD_MARK = [
  I32_CONST, 0, I32_CONST, 1, ...I32_STORE,
  I32_CONST, 4, I32_CONST, 2, ...I32_STORE,
  UNREACHABLE,
];
/** A behavior writing a record of a reason no runtime gives, 99, and trapping. */
const ENDS_FOR_NO_REASON = [
  I32_CONST, 0, I32_CONST, 1, ...I32_STORE,
  I32_CONST, 4, I32_CONST, ...sleb(99), ...I32_STORE,
  UNREACHABLE,
];
/**
 * A behavior writing a record of a position the model said gets no value, 9, whose words it says
 * are at 2^32, which the low half of `aux0` cut to 32 bits would read as nought, and trapping.
 */
const ENDS_POINTING_PAST_WASM32 = [
  I32_CONST, 0, I32_CONST, 1, ...I32_STORE,
  I32_CONST, 4, I32_CONST, 9, ...I32_STORE,
  I32_CONST, 16, I32_CONST, 1, ...I32_STORE,
  I32_CONST, 20, I32_CONST, 4, ...I32_STORE,
  UNREACHABLE,
];

/**
 * A module exporting what the glue calls and one behavior, `m.b`, answering an `Int`: the
 * behavior's body and the reset's as given, the failure record at `failure`, and `answer` where a
 * behavior answering it finds it.
 */
function module(given: { behavior: number[]; reset?: number[]; failure?: number; answer?: string | readonly number[] }):
  Uint8Array<ArrayBuffer> {
  const surface = {
    version: READS.surface,
    modules: [{
      name: "m",
      behaviors: [{
        name: "b", export: "m.b", published: true, implementation: "here",
        parameters: [], answers: { is: "scalar", scalar: "int" },
      }],
    }],
    declarations: [],
  };
  const I32 = 0x7f;
  const types = [
    [0x60, 0, 1, I32],
    [0x60, 1, I32, 1, I32],
    [0x60, 1, I32, 0],
    [0x60, 3, I32, I32, I32, 2, I32, I32],
    [0x60, 2, I32, I32, 2, I32, I32],
  ];
  const functions: [string, number, number[]][] = [
    ["__ronto_alloc", 1, [I32_CONST, ...sleb(1024)]],
    ["__ronto_alloc_mark", 0, [I32_CONST, ...sleb(4096)]],
    ["__ronto_alloc_reset", 2, given.reset ?? []],
    ["__souther_abi_version", 0, [I32_CONST, ...sleb(READS.abi)]],
    ["__souther_failure_addr", 0, [I32_CONST, ...sleb(given.failure ?? 0)]],
    ["__souther_failure_generation", 0, [I32_CONST, 0]],
    ["__souther_decode", 3, [I32_CONST, 0, I32_CONST, 0]],
    ["m.b", 4, given.behavior],
  ];
  const exports = [
    [...name("memory"), 0x02, 0],
    ...functions.map(([called], index) => [...name(called), 0x00, index]),
  ];
  const answer = bytesOf(given.answer ?? "{\"value\":1}");
  return new Uint8Array([
    0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00,
    ...section(1, vector(types)),
    ...section(3, vector(functions.map(([, type]) => [type]))),
    ...section(5, vector([[0x00, 1]])),
    ...section(7, vector(exports)),
    ...section(10, vector(functions.map(([, , body]) => sized([0, ...body, 0x0b])))),
    ...section(11, vector([[0x00, I32_CONST, ...sleb(2048), 0x0b, ...uleb(answer.length), ...answer]])),
    ...section(0, [...name("souther:surface"), ...new TextEncoder().encode(JSON.stringify(surface))]),
    ...section(0, [...name("souther:abi"), ...new Uint8Array(new Uint32Array([READS.abi]).buffer)]),
  ]);
}

function section(id: number, content: number[]): number[] {
  return [id, ...sized(content)];
}

function sized(content: number[]): number[] {
  return [...uleb(content.length), ...content];
}

function vector(items: number[][]): number[] {
  return [...uleb(items.length), ...items.flat()];
}

function name(text: string): number[] {
  return sized([...new TextEncoder().encode(text)]);
}

function uleb(value: number): number[] {
  const out: number[] = [];
  let rest = value;
  do {
    const byte = rest & 0x7f;
    rest >>>= 7;
    out.push(rest === 0 ? byte : byte | 0x80);
  } while (rest !== 0);
  return out;
}

function sleb(value: number): number[] {
  const out: number[] = [];
  let rest = value;
  for (;;) {
    const byte = rest & 0x7f;
    rest >>= 7;
    const done = (rest === 0 && (byte & 0x40) === 0) || (rest === -1 && (byte & 0x40) !== 0);
    out.push(done ? byte : byte | 0x80);
    if (done) {
      return out;
    }
  }
}
