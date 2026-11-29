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
import { Ended, load, READS } from "../src/index.ts";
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

  it("throws the trap as it was where the record cannot be read", async () => {
    const program = await load(module({ behavior: TRAPS, failure: 0x7fff_fff0 }));
    assert.throws(() => program.call("m.b", []),
      (thrown) => thrown instanceof WebAssembly.RuntimeError && /divide by zero/.test(thrown.message));
  });
});

const I32_CONST = 0x41;
const I32_STORE = [0x36, 0x02, 0x00];
const UNREACHABLE = 0x00;

/** A behavior answering `{"value":1}`, where the data segment put it. */
const ANSWERS_ONE = [I32_CONST, ...sleb(2048), I32_CONST, ...sleb(11)];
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

/**
 * A module exporting what the glue calls and one behavior, `m.b`, answering an `Int`: the
 * behavior's body and the reset's as given, and the failure record at `failure`.
 */
function module(given: { behavior: number[]; reset?: number[]; failure?: number }): Uint8Array<ArrayBuffer> {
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
  const answer = [...new TextEncoder().encode("{\"value\":1}")];
  return new Uint8Array([
    0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00,
    ...section(1, vector(types)),
    ...section(3, vector(functions.map(([, type]) => [type]))),
    ...section(5, vector([[0x00, 1]])),
    ...section(7, vector(exports)),
    ...section(10, vector(functions.map(([, , body]) => sized([0, ...body, 0x0b])))),
    ...section(11, vector([[0x00, I32_CONST, ...sleb(2048), 0x0b, ...uleb(answer.length), ...answer]])),
    ...section(0, [...name("souther:surface"), ...new TextEncoder().encode(JSON.stringify(surface))]),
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
