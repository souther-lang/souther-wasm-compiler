// A program, once loaded, is one each of its behaviors can be called on: whatever a call needs, from
// the caller or from the module, is made sure of when it loads, and a module missing any of it is
// refused then, naming what it was, and not on the first call that happens to reach it.

import assert from "node:assert/strict";
import { describe, it } from "node:test";
import * as glue from "../src/index.ts";
import { load, READS } from "../src/index.ts";
import { REPRESENTATION } from "../src/values.ts";
import { compiled } from "./compiled.ts";

async function sha256(bytes: Uint8Array<ArrayBuffer>): Promise<string> {
  const digest = new Uint8Array(await crypto.subtle.digest("SHA-256", bytes));
  return Array.from(digest, (byte) => byte.toString(16).padStart(2, "0")).join("");
}

/** An unsigned LEB128 at `at`: the value, and where what follows it starts. */
function leb(bytes: Uint8Array, at: number): [number, number] {
  let value = 0;
  let shift = 0;
  for (let next = at; ; shift += 7) {
    const byte = bytes[next++]!;
    value += (byte & 0x7f) * 2 ** shift;
    if ((byte & 0x80) === 0) {
      return [value, next];
    }
  }
}

function lebOf(value: number): number[] {
  const out: number[] = [];
  do {
    const byte = value & 0x7f;
    value = Math.floor(value / 128);
    out.push(value === 0 ? byte : byte | 0x80);
  } while (value !== 0);
  return out;
}

/** The module with every custom section called `name` left out, and one saying each of `said` put at its end. */
function withSection(bytes: Uint8Array, name: string, ...said: Uint8Array[]): Uint8Array<ArrayBuffer> {
  const kept: number[] = [...bytes.subarray(0, 8)];
  for (let at = 8; at < bytes.length;) {
    const [size, from] = leb(bytes, at + 1);
    const end = from + size;
    const [length, named] = bytes[at] === 0 ? leb(bytes, from) : [0, from];
    if (!(bytes[at] === 0 && new TextDecoder().decode(bytes.subarray(named, named + length)) === name)) {
      kept.push(...bytes.subarray(at, end));
    }
    at = end;
  }
  const encoded = new TextEncoder().encode(name);
  for (const each of said) {
    const payload = [...lebOf(encoded.length), ...encoded, ...each];
    kept.push(0, ...lebOf(payload.length), ...payload);
  }
  return new Uint8Array(kept);
}

const CLOCK = `module clock

behavior now : () -> Int

behavior today : () -> Int

behavior later : (n: Int) -> Int
    depends on now

let later (n, now) = now() + n

behavior tomorrow : (n: Int) -> Int
    depends on today

let tomorrow (n, today) = today() + n
`;

const SUPPLIED = { "clock.now": () => 100n, "clock.today": () => 0n };

/**
 * The module with one name it imports or exports written as another of the same length: the name
 * as the module's import or export section holds it, its length before it, and nowhere else, so
 * what the surface says of it is left as it was.
 */
function renamed(bytes: Uint8Array, from: string, to: string): Uint8Array {
  assert.equal(to.length, from.length);
  const held = new Uint8Array([from.length, ...new TextEncoder().encode(from)]);
  const at: number[] = [];
  for (let i = 0; i + held.length <= bytes.length; i++) {
    if (held.every((byte, k) => bytes[i + k] === byte)) {
      at.push(i);
    }
  }
  assert.equal(at.length, 1, `${from} is named once by its length`);
  const copy = new Uint8Array(bytes);
  copy.set(new TextEncoder().encode(to), at[0]! + 1);
  return copy;
}

// One test at a time: one of them watches what is instantiated, which every other one does too.
describe("loading", () => {
  it("refuses a program reaching out for what nothing was supplied for, naming each", async () => {
    const { bytes } = await compiled(CLOCK);
    await assert.rejects(load(bytes), /no function was supplied for: clock\.now, clock\.today$/);
    await assert.rejects(load(bytes, { "clock.now": () => 1n }), /no function was supplied for: clock\.today$/);
  });

  it("refuses something other than a function supplied for what the program reaches out for", async () => {
    const { bytes } = await compiled(CLOCK);
    const supplied = { "clock.now": 1n, "clock.today": () => 1n } as never;
    await assert.rejects(load(bytes, supplied), /no function was supplied for: clock\.now$/);
  });

  // Instantiating a module runs it, so what it needs of the caller is made sure of before.
  it("refuses what was not supplied before the module is instantiated", async (t) => {
    const { bytes } = await compiled(CLOCK);
    const instantiate = t.mock.method(WebAssembly, "instantiate");
    await assert.rejects(load(bytes, { "clock.today": () => 0n }), /no function was supplied for: clock\.now$/);
    assert.equal(instantiate.mock.callCount(), 0);
    await load(bytes, SUPPLIED);
    assert.equal(instantiate.mock.callCount(), 1);
  });

  // A binding is written from a module and for how this package represents its values, and a page
  // holding one written for another representation would read values its types do not describe.
  // Which of the two is not the binding's is said, and not worked out from a fingerprint of both.
  it("refuses a binding of another representation or another surface, saying which, and loads its own", async () => {
    const { bytes } = await compiled(CLOCK);
    const [, held] = glue.surfaceOf(await WebAssembly.compile(bytes));
    const own = await glue.contractOf(held);
    assert.deepEqual(own, { surface: await sha256(held), representation: REPRESENTATION });
    await assert.rejects(load(bytes, SUPPLIED, { ...own, representation: REPRESENTATION - 1 }),
      /earlier @souther-lang\/wasm .*\(representation 1\).*generate the binding again$/);
    await assert.rejects(load(bytes, SUPPLIED, { ...own, representation: REPRESENTATION + 1 }),
      /later @souther-lang\/wasm .*\(representation 3\).*install the @souther-lang\/wasm the binding was generated with$/);
    await assert.rejects(load(bytes, SUPPLIED, { ...own, surface: "0".repeat(64) }),
      /surface is not the one the binding was generated from: [0-9a-f]{64}, where the binding says 0{64}$/);
    await load(bytes, SUPPLIED, own);
  });

  // A binding generated before contracts says one fingerprint of the surface and the representation.
  it("loads a binding saying one fingerprint where it is this representation's, and refuses it otherwise", async () => {
    const { bytes } = await compiled(CLOCK);
    const [, held] = glue.surfaceOf(await WebAssembly.compile(bytes));
    const said = new TextEncoder().encode(`representation ${REPRESENTATION}\n`);
    await load(bytes, SUPPLIED, await sha256(new Uint8Array([...said, ...held])));
    for (const other of [await sha256(held), await sha256(new Uint8Array([...new TextEncoder().encode("representation 1\n"), ...held]))]) {
      await assert.rejects(load(bytes, SUPPLIED, other), /as one fingerprint.*generate the binding again$/);
    }
  });

  // Which ABI the runtime is is read off the module, and a module of another is not run to ask it.
  it("refuses a module of another ABI, or saying none, or saying it twice, before it is instantiated", async (t) => {
    const { bytes } = await compiled(CLOCK);
    const instantiate = t.mock.method(WebAssembly, "instantiate");
    const word = (abi: number) => new Uint8Array(new Uint32Array([abi]).buffer);
    await assert.rejects(load(withSection(bytes, "souther:abi", word(READS.abi + 1)), SUPPLIED),
      new RegExp(`runtime is ABI ${READS.abi + 1}, and this glue calls ABI ${READS.abi}$`));
    await assert.rejects(load(withSection(bytes, "souther:abi"), SUPPLIED),
      /carries no souther:abi section.*Compile it again$/);
    await assert.rejects(load(withSection(bytes, "souther:abi", word(READS.abi), word(READS.abi)), SUPPLIED),
      /carries 2 souther:abi sections, and the glue reads one of four bytes$/);
    await assert.rejects(load(withSection(bytes, "souther:abi", new Uint8Array([READS.abi])), SUPPLIED),
      /carries 1 souther:abi sections of 1 bytes, and the glue reads one of four bytes$/);
    assert.equal(instantiate.mock.callCount(), 0);
  });

  // What the module exports is read off the module, so one lacking any of it is not run either.
  it("refuses a module lacking what this glue calls before it is instantiated", async (t) => {
    const { bytes } = await compiled(CLOCK);
    const instantiate = t.mock.method(WebAssembly, "instantiate");
    await assert.rejects(load(renamed(bytes, "clock.later", "clock.latex"), SUPPLIED),
      /does not export what this glue calls: clock\.later \(function\)$/);
    assert.equal(instantiate.mock.callCount(), 0);
  });

  it("refuses a module whose runtime answers another ABI than the module says", async () => {
    const { bytes } = await compiled(CLOCK);
    const instantiate = WebAssembly.instantiate;
    const lying = (async (module: WebAssembly.Module, imports: WebAssembly.Imports) => {
      const instance = await instantiate(module, imports);
      return { exports: { ...instance.exports, __souther_abi_version: () => READS.abi - 1 } };
    }) as unknown as typeof WebAssembly.instantiate;
    WebAssembly.instantiate = lying;
    try {
      await assert.rejects(load(bytes, SUPPLIED),
        new RegExp(`says its runtime is ABI ${READS.abi}, and its runtime answers that it is ABI ${READS.abi - 1}$`));
    } finally {
      WebAssembly.instantiate = instantiate;
    }
  });

  it("makes a program by loading one and in no other way", () => {
    assert.equal("Program" in glue, false);
  });

  it("calls what it was loaded with, whatever is put under the name afterwards", async () => {
    const { bytes } = await compiled(CLOCK);
    const supplied: Record<string, () => bigint> = { ...SUPPLIED };
    const program = await load(bytes, supplied);
    supplied["clock.now"] = () => 200n;
    assert.equal(program.call("clock.later", [1n]).value, 101n);
    delete supplied["clock.now"];
    assert.equal(program.call("clock.later", [2n]).value, 102n);
  });

  it("calls what answers as a function, and not as a method of anything", async () => {
    const { bytes } = await compiled(CLOCK);
    const seen: unknown[] = [];
    const program = await load(bytes, {
      "clock.now": function (this: unknown) {
        seen.push(this);
        return 1n;
      },
      "clock.today": () => 0n,
    });
    assert.equal(program.call("clock.later", [1n]).value, 2n);
    assert.deepEqual(seen, [undefined]);
  });

  it("refuses a module importing anything but what this glue hands it, naming it", async () => {
    const { bytes } = await compiled(CLOCK);
    await assert.rejects(load(renamed(bytes, "host_call", "host_ring"), SUPPLIED),
      /does not hand it: souther\.host_ring \(function\)$/);
  });

  it("refuses a module lacking what the runtime exports, naming it", async () => {
    const { bytes } = await compiled(CLOCK);
    await assert.rejects(load(renamed(bytes, "__souther_failure_addr", "__souther_failure_adds"), SUPPLIED),
      /does not export what this glue calls: __souther_failure_addr \(function\)$/);
    await assert.rejects(load(renamed(bytes, "memory", "memorx"), SUPPLIED),
      /does not export what this glue calls: memory \(memory\)$/);
  });

  it("refuses a module lacking a behavior its surface says it exports, naming it", async () => {
    const { bytes } = await compiled(CLOCK);
    await assert.rejects(load(renamed(bytes, "clock.later", "clock.latex"), SUPPLIED),
      /does not export what this glue calls: clock\.later \(function\)$/);
  });
});
