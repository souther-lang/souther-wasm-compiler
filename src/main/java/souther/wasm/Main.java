package souther.wasm;

import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import souther.compiler.CompilationSources;
import souther.compiler.CompilationSources.SourceFile;
import souther.compiler.command.Environment;
import souther.compiler.command.TargetCommand;
import souther.compiler.command.Why;
import souther.compiler.diag.CompileException;
import souther.compiler.io.Place;
import souther.compiler.io.WholeFile;
import souther.compiler.meta.ModulePath;
import souther.compiler.program.CheckedProgram;
import souther.wasm.link.Component;
import souther.wasm.link.Offering;
import souther.wasm.link.ProgramRefused;
import souther.wasm.link.TypedOffering;
import souther.wasm.link.TypedWitText;
import souther.wasm.link.WitText;
import souther.wasm.lower.NotLowered;
import souther.wasm.lower.WasmCompiler;

/**
 * Compiles Souther sources named on a command line.
 *
 * <p>The command line is what {@code souther compile --target wasm} hands over after the target's
 * name, verbatim: the CLI finds this jar by its {@code META-INF/souther/backend.properties}, loads
 * it beside its own compiler and runs this, the command the jar provides, in its own JVM. So the
 * compiler a program is read with here is the CLI's, and the jar holds none.
 *
 * <p>What it writes is a core module, or a component where one is asked for. Everything it can say
 * about why it did not goes to the error stream and nothing goes to the output file, so a build
 * that stopped leaves no half-written module for the next step to pick up.
 */
public final class Main implements TargetCommand {

    private static final String USAGE = """
            souther compile --target wasm — compiles a Souther program to WebAssembly

              souther compile --target wasm <source or directory>... -o <file> [--component]
                  [--wit <file>] [--component-abi json|typed]

              -o <file>     where to write. Required.
              --component   write a component, one interface per Souther module, rather than a
                            core module. A behavior crosses as func(arguments: string) -> string.
              --wit <file>  also write what the program offers, as a reader of interfaces reads
                            it. The same whether a component is written or not.
              --component-abi json|typed
                            how a component's functions cross, and what --wit writes. json, the
                            default, is the string above, under souther:program@%s. typed takes
                            and answers the types of the model, under souther:typed-program@%s,
                            each module's types an interface of souther:typed-types@%s.

            A directory is read for the .sou files under it, in the order their paths sort; a
            link under it is refused rather than followed. A lone file with no module header is
            named after the file.
            """.formatted(Component.VERSION, TypedOffering.VERSION, TypedOffering.VERSION);

    /** For the loader that finds this as the command the jar provides. */
    public Main() {
    }

    /**
     * Runs one command line and answers what the process should exit with.
     *
     * <p>What was written is said on the environment's output and why nothing was on its error
     * output, and a file the line names is read from the directory the environment is run in.
     *
     * @param given the command line
     * @param environment what the run was handed
     * @return nothing wrong, a program refused, or a command line that named no compile
     */
    @Override
    public int run(List<String> given, Environment environment) {
        String[] arguments = given.toArray(String[]::new);
        PrintStream out = environment.out();
        PrintStream problems = environment.err();
        // Every part of the line is read before anything is said of it, and each part that is
        // wrong is said on its own, so a reader is not left to compare the line with the usage to
        // find which part it was.
        List<Path> sources = new ArrayList<>();
        Map<String, Path> files = new HashMap<>();
        Map<String, Path> places = new HashMap<>();
        Set<String> asked = new HashSet<>();
        boolean component = false;
        String abi = null;
        List<String> complaints = new ArrayList<>();
        for (int i = 0; i < arguments.length; i++) {
            String held = arguments[i];
            switch (held) {
                case "-o", "--wit" -> {
                    asked.add(held);
                    // What follows an option that names a file is that file, unless it is another
                    // option: a line that left the file out does not write to a file named
                    // after the option that came next.
                    if (i + 1 == arguments.length || arguments[i + 1].startsWith("-")) {
                        complaints.add(held + " names no file");
                    } else if (files.containsKey(held)) {
                        i++;
                        complaints.add(held + " is given more than once, and names one file");
                    } else {
                        Path into = named(environment, arguments[++i], complaints);
                        // Written beside where it goes and moved there, so where it goes has a
                        // directory it stands in and a name of its own, which the root of a
                        // file system has neither of. Where it goes is the place the path reaches
                        // as the system resolves it, a link and a `..` after it included.
                        if (into != null) {
                            try {
                                places.put(held, Place.fileReachedBy(into));
                            } catch (IOException e) {
                                complaints.add(held + " names " + arguments[i] + ", which is no"
                                        + " place to write to: " + Why.of(e));
                            }
                        }
                        files.put(held, into);
                    }
                }
                case "--component" -> component = true;
                case "--component-abi" -> {
                    if (i + 1 == arguments.length || arguments[i + 1].startsWith("-")) {
                        complaints.add("--component-abi names no ABI: it is json or typed");
                    } else if (abi != null) {
                        i++;
                        complaints.add("--component-abi is given more than once, and names one"
                                + " ABI");
                    } else {
                        abi = arguments[++i];
                        if (!ABIS.contains(abi)) {
                            complaints.add("no such component ABI: " + abi
                                    + "; it is json or typed");
                        }
                    }
                }
                case "-h", "--help" -> {
                    out.print(USAGE);
                    return NOTHING_WRONG;
                }
                default -> {
                    if (held.startsWith("-")) {
                        complaints.add("no such option: " + held);
                    } else {
                        sources.add(named(environment, held, complaints));
                    }
                }
            }
        }
        if (sources.isEmpty()) {
            complaints.add("nothing named to compile");
        }
        if (!asked.contains("-o")) {
            complaints.add("-o is required: it names where to write the module");
        }
        // An ABI is how a component crosses, and the interfaces --wit writes are a component's: a
        // line naming one and asking for neither has said something nothing here does.
        if (abi != null && !component && !asked.contains("--wit")) {
            complaints.add("--component-abi says how a component crosses, and nothing here"
                    + " writes one or what one offers: add --component or --wit");
        }
        // One file cannot be both: the second written would be the only one there, under a line
        // saying the first was written. One file is one place, however the two paths spell it.
        if (places.get("-o") != null && places.get("-o").equals(places.get("--wit"))) {
            complaints.add("-o and --wit name the same file: " + files.get("-o"));
        }
        if (!complaints.isEmpty()) {
            complaints.forEach(problems::println);
            problems.print(USAGE);
            return WRONG_COMMAND;
        }
        Path into = files.get("-o");
        Path offering = files.get("--wit");
        boolean typed = TYPED.equals(abi);

        CompilationSources read;
        try {
            read = read(sources);
        } catch (IOException | UncheckedIOException e) {
            problems.println(Why.of(e));
            return WRONG_COMMAND;
        }
        int count = read.texts().size();
        if (count == 0) {
            problems.println("nothing to compile: no .sou file among what was named");
            return WRONG_COMMAND;
        }

        byte[] written;
        String offers = null;
        try {
            CheckedProgram program = CheckedProgram.of(read, ModulePath.EMPTY,
                    environment.compileTerms());
            // What the program offers is settled before anything is lowered, where an interface
            // is written at all, so a program it refuses is refused before the work of writing a
            // module it will not be given. A component comes with the offering it was built from
            // (JsonCompiled, TypedCompiled), and the interfaces written beside it are written from
            // that one, so what the file says the component offers is what the component was
            // built to. Written beside a core module, they are made from the program first.
            if (!component) {
                Offering jsonOffering = !typed && offering != null
                        ? WasmCompiler.offering(program) : null;
                TypedOffering typedOffering = typed && offering != null
                        ? WasmCompiler.typedOffering(program) : null;
                written = WasmCompiler.compile(program);
                if (offering != null) {
                    offers = typed ? TypedWitText.written(typedOffering)
                            : WitText.written(jsonOffering);
                }
            } else if (typed) {
                WasmCompiler.TypedCompiled compiled = WasmCompiler.compiledTyped(program);
                written = compiled.component();
                if (offering != null) {
                    offers = TypedWitText.written(compiled.build().offering());
                }
            } else {
                WasmCompiler.JsonCompiled compiled = WasmCompiler.compiledJson(program);
                written = compiled.component();
                if (offering != null) {
                    offers = WitText.written(compiled.offering());
                }
            }
        } catch (CompileException e) {
            Refusal.lines(e, read).forEach(problems::println);
            return REFUSED;
        } catch (ProgramRefused e) {
            // A program the language takes and the interface it is asked to cross cannot write:
            // two behaviors one name, a type that holds itself.
            problems.println(Why.of(e));
            return REFUSED;
        } catch (NotLowered e) {
            // What this backend does not write yet, which is a different thing from a program the
            // language refuses — so it says which it was rather than one word for both.
            problems.println("this backend does not write that yet: " + Why.of(e));
            return REFUSED;
        }
        // Nothing else thrown on the way is the program's. A link that finds the runtime of
        // another ABI, a module read back wrong, a runtime this build does not carry: each is
        // this backend's own failure, and goes on to the command line, which says it as one with
        // everything that caused it (TargetCommand). Said here as a program refused, it would send
        // the program's author to look for what is wrong with their program.

        // Each written whole beside the place it goes, in the directory that place is in, and only
        // then moved there, the module last (WholeFile): written straight onto its path, a write
        // cut short would leave the start of a module where the last build's whole one was, and a
        // module written before the interfaces it goes with could be left beside the last build's.
        try {
            Path modulePlace = places.get("-o");
            Files.createDirectories(modulePlace.getParent());
            try (WholeFile.Beside module = WholeFile.beside(modulePlace, written)) {
                if (offering != null) {
                    Path offeringPlace = places.get("--wit");
                    Files.createDirectories(offeringPlace.getParent());
                    try (WholeFile.Beside interfaces = WholeFile.beside(offeringPlace,
                            offers.getBytes(StandardCharsets.UTF_8))) {
                        interfaces.moveIntoPlace();
                    }
                }
                module.moveIntoPlace();
            }
        } catch (IOException e) {
            // What was left beside a place where one was not moved is carried by the failure,
            // and said after it (Why): it changes nothing of what was written or of why it was not.
            problems.println(Why.of(e));
            return WRONG_COMMAND;
        }
        out.println("wrote " + into + " from " + count + (count == 1 ? " source" : " sources"));
        return NOTHING_WRONG;
    }

    /**
     * A file {@code written} names, read from the directory the environment is run in, or null
     * where it names none a file system reads, which is said among the {@code complaints} as
     * every other part of a line written wrong is.
     */
    private static Path named(Environment environment, String written, List<String> complaints) {
        try {
            return environment.path(written);
        } catch (InvalidPathException e) {
            complaints.add(written + " names no file: " + Why.of(e));
            return null;
        }
    }

    /** The ABI a component crosses in that takes and answers the model's types. */
    private static final String TYPED = "typed";

    /** The ABIs a component may cross in: JSON text, the default, or the model's types. */
    private static final Set<String> ABIS = Set.of("json", TYPED);

    /** Nothing wrong: a module was written. */
    private static final int NOTHING_WRONG = 0;
    /** A program the language or this backend would not write. */
    private static final int REFUSED = 1;
    /** A command line naming no compile this could run. */
    private static final int WRONG_COMMAND = 2;

    /**
     * The sources a command line named, read: a file as itself, and a directory as every
     * {@code .sou} under it, read the way Souther reads a tree of sources.
     *
     * <p>Held as one value from here on, because what the program is checked from, what a lone file
     * with no header is called, and what a refusal is quoted from are one list of texts in one
     * order, and the compile is the one that says which id each gets. A link found under a named
     * directory is refused rather than followed, as {@code souther compile} refuses it.
     */
    private static CompilationSources read(List<Path> named) throws IOException {
        List<SourceFile> files = new ArrayList<>();
        for (Path each : named) {
            if (Files.isDirectory(each)) {
                files.addAll(CompilationSources.readTree(each));
            } else if (Files.isRegularFile(each)) {
                files.add(new SourceFile(each.toString(),
                        Files.readString(each, StandardCharsets.UTF_8)));
            } else {
                throw new IOException("no such file: " + each);
            }
        }
        return CompilationSources.files(files);
    }
}
