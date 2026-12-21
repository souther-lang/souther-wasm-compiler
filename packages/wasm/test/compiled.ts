// What the package's tests compile, compiled once for every test that asks for the same model, and
// the one way they compile: `compiling.test.ts` holds every other test file to asking here.
//
// A model is compiled as a user compiles one: `souther compile --target wasm`, the command line on
// the PATH, which loads this backend beside its own compiler. The backend is the repository's own
// build, the one jar in a SOUTHER_HOME of the tests' own, so whatever else is installed is not
// what is tested. What compiling costs is a JVM started. A model asked for again is answered from
// what was started for it the first time, and models asked for together are compiled side by side.

import assert from "node:assert/strict";
import { execFile } from "node:child_process";
import {
  existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, symlinkSync, writeFileSync,
} from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { promisify } from "node:util";

/**
 * The package's directory, the nearest above this file that holds a package.json: the tests run
 * from test/ as TypeScript, and the installed test also from the directory it is compiled into.
 */
export const PACKAGE = packageRoot(import.meta.dirname);

/** The repository's root, where the compiler is built. */
export const ROOT = join(PACKAGE, "..", "..");

function packageRoot(from: string): string {
  for (let at = from; ; at = dirname(at)) {
    if (existsSync(join(at, "package.json"))) {
      return at;
    }
    if (dirname(at) === at) {
      throw new Error(`no package.json above ${from}`);
    }
  }
}

/** A compiled model: the directory it was compiled in, and the module. */
export interface Compiled {
  readonly at: string;
  readonly bytes: Uint8Array<ArrayBuffer>;
}

const run = promisify(execFile);
const held = new Map<string, Promise<Compiled>>();

/** The module compiled from `model`, a source or one per module, once for every test that asks for it. */
export function compiled(model: string | readonly string[]): Promise<Compiled> {
  const sources = typeof model === "string" ? [model] : model;
  const asked = JSON.stringify(sources);
  let answer = held.get(asked);
  if (answer === undefined) {
    answer = compiling(sources);
    held.set(asked, answer);
  }
  return answer;
}

async function compiling(sources: readonly string[]): Promise<Compiled> {
  const at = mkdtempSync(join(tmpdir(), "souther-wasm-"));
  sources.forEach((source, n) => writeFileSync(join(at, `model${n}.sou`), source));
  await run("souther", ["compile", "--target", "wasm", at, "-o", join(at, "model.wasm")],
    { env: { ...process.env, SOUTHER_HOME: backendHome() } });
  return { at, bytes: new Uint8Array(readFileSync(join(at, "model.wasm"))) };
}

let home: string | undefined;

/**
 * A SOUTHER_HOME whose `backends` holds the jar the repository built and nothing else, made once.
 * A link and not a copy, as the README installs one, so it is the jar `mvn package` last wrote.
 */
function backendHome(): string {
  if (home === undefined) {
    const jar = readdirSync(join(ROOT, "target")).find((name) => name.endsWith("-cli.jar"));
    assert.ok(jar, "the backend is built: mvn package at the repository's root");
    const made = mkdtempSync(join(tmpdir(), "souther-home-"));
    mkdirSync(join(made, "backends"));
    symlinkSync(join(ROOT, "target", jar), join(made, "backends", jar));
    home = made;
  }
  return home;
}
