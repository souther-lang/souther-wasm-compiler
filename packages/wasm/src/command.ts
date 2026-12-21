// What the line that writes a binding asks for, read whole before anything is said of it.

export const USAGE = "usage: souther-wasm-bindings <module.wasm> -o <binding.ts> [--runtime <specifier>]\n";

/** Each option that names something, and what it names. */
const NAMING = { "-o": "file", "--runtime": "specifier" } as const;

/** What a line asks for: the help, a binding written, or what is wrong with it, each part on its own. */
export type Asked =
  | { readonly is: "help" }
  | { readonly is: "write"; readonly module: string; readonly output: string; readonly runtime: string | undefined }
  | { readonly is: "wrong"; readonly complaints: readonly string[] };

/**
 * What `args` asks for. Every part of the line is read before anything is said of it, and each part
 * that is wrong is said on its own, so a reader is not left to compare the line with the usage to
 * find which part it was.
 */
export function asked(args: readonly string[]): Asked {
  const modules: string[] = [];
  const named = new Map<string, string>();
  const given = new Set<string>();
  const complaints: string[] = [];
  for (let i = 0; i < args.length; i++) {
    const held = args[i]!;
    if (held === "-h" || held === "--help") {
      return { is: "help" };
    }
    if (Object.hasOwn(NAMING, held)) {
      const option = held as keyof typeof NAMING;
      given.add(option);
      // What follows an option that names something is what it names, unless it is another option: a
      // line that left it out does not write to a file named after the option that came next.
      const next = args[i + 1];
      if (next === undefined || next.startsWith("-")) {
        complaints.push(`${option} names no ${NAMING[option]}`);
      } else if (named.has(option)) {
        i++;
        complaints.push(`${option} is given more than once, and names one ${NAMING[option]}`);
      } else {
        named.set(option, next);
        i++;
      }
    } else if (held.startsWith("-")) {
      complaints.push(`no such option: ${held}`);
    } else {
      modules.push(held);
    }
  }
  if (modules.length === 0) {
    complaints.push("no module named to write the binding of");
  } else if (modules.length > 1) {
    complaints.push(`a binding is of one module, and this names ${modules.length}: ${modules.join(", ")}`);
  }
  if (!given.has("-o")) {
    complaints.push("-o is required: it names where to write the binding");
  }
  if (complaints.length > 0) {
    return { is: "wrong", complaints };
  }
  return { is: "write", module: modules[0]!, output: named.get("-o")!, runtime: named.get("--runtime") };
}
