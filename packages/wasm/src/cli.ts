#!/usr/bin/env node
// Writes the TypeScript binding of a compiled Souther module.
//
//     souther-wasm-bindings <module.wasm> -o <binding.ts> [--runtime <specifier>]
//
// What is written is read off the module and nothing else, so the binding is written again
// whenever the module is: a binding generated from one module refuses to load another.

import { readFileSync, writeFileSync } from "node:fs";
import { asked, USAGE } from "./command.ts";
import { bindingFor } from "./generate.ts";
import { fingerprintOf, surfaceOf } from "./index.ts";

const line = asked(process.argv.slice(2));
if (line.is === "help") {
  process.stdout.write(USAGE);
  process.exit(0);
}
if (line.is === "wrong") {
  process.stderr.write(line.complaints.map((each) => `${each}\n`).join("") + USAGE);
  process.exit(2);
}

const module = await WebAssembly.compile(readFileSync(line.module));
const [surface, held] = surfaceOf(module);
writeFileSync(line.output, bindingFor(surface, await fingerprintOf(held), line.runtime));
process.stdout.write(`wrote ${line.output} from ${line.module}\n`);
