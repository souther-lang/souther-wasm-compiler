// What a value read at the boundary comes to, held on the TypeScript side to the same fixtures the
// JVM and the wasm module are held to (conformance/issues), down to the sentence a person reads.
//
// The compiler is the repository's own, run as a command: a module compiled from each fixture's
// model is loaded through this package, each case is read as its type, and what comes back is held
// to the fixture's issues and what this package says of them to the messages the JVM's resolver
// wrote from Raoh's catalog.
//
// A fixture is read as Raoh reads JSON, and so is what is compared with it: a case's input is the
// value of Raoh's input model the fixture writes, every number the digits it was written as, which
// is what a page hands a decoder; and what comes back is held to what the case expects as one JSON
// value is to another (`sameJson`), a number never text and an amount at the scale it is written.

import assert from "node:assert/strict";
import { readdirSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { describe, it } from "node:test";
import { type Issue, parse, stringify } from "@raoh/core";
import { load, messageOf, type Program, surfaceOf } from "../src/index.ts";
import { Values } from "../src/values.ts";
import { compiled, ROOT } from "./compiled.ts";
import { sameJson } from "./same-json.ts";

const FIXTURES = join(ROOT, "conformance", "issues");

/** A fixture as Raoh reads it: every object a `Map`, every number a `JsonNumber` of its digits. */
function fixture(file: string): Map<string, unknown> {
  return parse(readFileSync(file, "utf-8")) as Map<string, unknown>;
}

/** An issue as the module wrote it, as JSON Raoh reads: its metadata numbers the digits Raoh writes of them. */
function written(issue: Issue): unknown {
  return parse(stringify({
    path: issue.path.toString(),
    code: issue.code,
    messageKey: issue.messageKey,
    meta: issue.meta,
    ...(issue.givenMessage === undefined ? {} : { message: issue.givenMessage }),
  }));
}

async function loaded(model: string): Promise<Program> {
  return load((await compiled(model)).bytes);
}

// Every fixture's module is compiled at once, side by side, before any is read: what compiling costs
// is a compiler started, and starting three one after another is waiting three times.
const names = readdirSync(FIXTURES).filter((each) => each.endsWith(".json")).sort();
const modelOf = (name: string): string => fixture(join(FIXTURES, name)).get("model") as string;
const programs = new Map(names.map((name) => [name, loaded(modelOf(name))]));
/** What each fixture's module says of its values, which is how this package writes one back. */
const valuesOf = new Map(names.map((name) => [name, (async () => {
  const [surface] = surfaceOf(await WebAssembly.compile((await compiled(modelOf(name))).bytes));
  return new Values(surface);
})()]));

for (const name of names) {
  const cases = fixture(join(FIXTURES, name)).get("cases") as Map<string, unknown>[];
  describe(name, async () => {
    const program = await programs.get(name)!;
    for (const each of cases) {
      const type = each.get("type") as string;
      it(each.get("about") as string, async () => {
        const read = program.decode(type, each.get("input"));
        const expect = each.get("expect");
        if (expect instanceof Map) {
          assert.ok(read.issues === undefined, `${JSON.stringify(read.issues)}`);
          // The value as this package hands it back to the module, which is what it read.
          const at = type.lastIndexOf(".");
          const shape = { is: "declared", module: type.slice(0, at), name: type.slice(at + 1) } as const;
          const values = await valuesOf.get(name)!;
          const answered = parse(stringify(values.written(shape, read.value)));
          assert.ok(sameJson(answered, expect.get("value")),
            `${stringify(answered)} is what was read, where the case expects ${stringify(expect.get("value"))}`);
          return;
        }
        const issues = read.issues?.list ?? [];
        const answered = issues.map(written);
        assert.ok(sameJson(answered, expect), `${stringify(answered)} is what was said, where the case expects ${stringify(expect)}`);
        const messages = each.get("messages") as Map<string, unknown> | undefined;
        assert.ok(messages, "a case with issues says what is read of them");
        assert.deepEqual(issues.map((issue) => messageOf(issue, "en")), messages.get("en"));
        assert.deepEqual(issues.map((issue) => messageOf(issue, "ja")), messages.get("ja"));
      });
    }
  });
}
