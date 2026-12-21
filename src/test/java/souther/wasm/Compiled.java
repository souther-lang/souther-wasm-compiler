package souther.wasm;

import java.util.List;
import java.util.Map;
import souther.compiler.Compiler;
import souther.compiler.jvm.ClassFileImage;
import souther.compiler.program.CheckedProgram;
import souther.wasm.lower.LeafTelling;
import souther.wasm.lower.WasmCompiler;

/**
 * What the tests compile, compiled once for every test that compiles the same thing.
 *
 * <p>Many tests here run one program against many inputs, and each used to check and compile it
 * again; the check is most of what a test costs. A checked program is a snapshot nothing can
 * change, so one checked once is the same program for every test that asks, and the module
 * written from it is the same bytes.
 *
 * <p>Shaped as the calls it stands for, argument for argument — {@link #program} for
 * {@code CheckedProgram.of}, {@link #module} for {@code WasmCompiler.compile} — so a test reads as
 * it did. Each answer is held under everything that decides it: a program under its sources, and a
 * module or a component under the program it was written from, which is one instance per sources.
 * A program read off a module path, a module linked against another runtime, and a test about what
 * compiling costs or whether it answers alike twice ask the compiler themselves.
 *
 * <p>Bytes are handed out as a copy: a test that wrote into what it was handed would otherwise be
 * writing into every other test's module.
 *
 * <p>The one way the tests compile, which {@code EveryTestCompilesThroughCompiledTest} holds them
 * to: a test that compiles for itself compiles again for every case that asks, and that is how the
 * suite came to spend most of its time doing so twice over.
 */
public final class Compiled {

    /** As many as a test class asks for in turn; what was asked longer ago is asked again rarely
     *  enough that keeping it would cost more than checking it again. */
    private static final int KEPT = 8;

    private static final Recent<List<String>, CheckedProgram> PROGRAMS = new Recent<>(KEPT);
    private static final Recent<CheckedProgram, byte[]> MODULES = new Recent<>(KEPT);
    private static final Recent<CheckedProgram, byte[]> COMPONENTS = new Recent<>(KEPT);
    private static final Recent<CheckedProgram, byte[]> UNSHAKEN = new Recent<>(KEPT);
    private static final Recent<CheckedProgram, WasmCompiler.TypedCompiled> TYPED =
            new Recent<>(KEPT);

    private Compiled() {
    }

    private static final Recent<List<String>, Defined> JVM = new Recent<>(KEPT);

    /**
     * The classes the JVM backend writes for {@code sources}, defined in a loader of their own,
     * written once for every test that asks: what a generated class is asked holds nothing one
     * asking leaves for the next.
     */
    public static ClassLoader jvm(List<String> sources) {
        return jvmClasses(sources);
    }

    /** {@link #jvm}, as the loader a class standing beside the written ones is defined into. */
    static Defined jvmClasses(List<String> sources) {
        return JVM.of(List.copyOf(sources), kept -> kept, written -> new Defined(
                Compiler.compileModules(written), Compiled.class.getClassLoader()));
    }

    /** {@code CheckedProgram.of(sources)}, checked once. A program refused is refused every time. */
    public static CheckedProgram program(List<String> sources) {
        return PROGRAMS.of(List.copyOf(sources), kept -> kept, CheckedProgram::of);
    }

    /** {@code WasmCompiler.compile(program)}, written once for each program. */
    public static byte[] module(CheckedProgram program) {
        return MODULES.of(program, kept -> kept, WasmCompiler::compile).clone();
    }

    private record Told(CheckedProgram program, LeafTelling telling) {
    }

    private static final Recent<Told, byte[]> TOLD = new Recent<>(KEPT);

    /**
     * {@code WasmCompiler.compile(program, telling)}, written once for each program and way of
     * telling a leaf.
     */
    public static byte[] module(CheckedProgram program, LeafTelling telling) {
        return TOLD.of(new Told(program, telling), kept -> kept,
                each -> WasmCompiler.compile(each.program(), each.telling())).clone();
    }

    /** {@code WasmCompiler.unshaken(program)}, written once for each program. */
    public static byte[] unshaken(CheckedProgram program) {
        return UNSHAKEN.of(program, kept -> kept, WasmCompiler::unshaken).clone();
    }

    /** {@code WasmCompiler.compileAsComponent(program)}, written once for each program. */
    public static byte[] component(CheckedProgram program) {
        return COMPONENTS.of(program, kept -> kept, WasmCompiler::compileAsComponent).clone();
    }

    /** {@code WasmCompiler.typedCore(program)}, written once for each program. */
    public static byte[] typedCore(CheckedProgram program) {
        return typed(program).core().clone();
    }

    /**
     * {@code WasmCompiler.compiledTyped(program)}, written once for each program: the core module
     * and what it was compiled with, its offering among it. What it holds is shared, so a caller
     * reads it and does not change it.
     */
    public static WasmCompiler.TypedCompiled typed(CheckedProgram program) {
        return TYPED.of(program, kept -> kept, WasmCompiler::compiledTyped);
    }

    /**
     * The program's own core module inside the JSON component {@link #component} writes: what
     * a component runtime runs, with the functions a lift calls beside the behaviors' own. Told
     * from the modules the component carries beside it, which stand in for the calls out of it,
     * by the surface it alone says.
     */
    public static byte[] insideComponent(CheckedProgram program) {
        byte[] component = component(program);
        List<byte[]> modules = new java.util.ArrayList<>();
        int at = 8;
        while (at < component.length) {
            int id = component[at++] & 0xff;
            int length = 0;
            int shift = 0;
            while (true) {
                int piece = component[at++] & 0xff;
                length |= (piece & 0x7f) << shift;
                if ((piece & 0x80) == 0) {
                    break;
                }
                shift += 7;
            }
            if (id == SEC_CORE_MODULE) {
                byte[] module = java.util.Arrays.copyOfRange(component, at, at + length);
                if (Running.carries(module, "souther:surface")) {
                    modules.add(module);
                }
            }
            at += length;
        }
        if (modules.size() != 1) {
            throw new IllegalStateException("a component carrying " + modules.size()
                    + " core modules that say a surface, where the program is one");
        }
        return modules.getFirst();
    }

    private static final int SEC_CORE_MODULE = 1;

    /**
     * Classes the JVM wrote, defined as they are asked for, and any a test defines beside them: in
     * this loader, a class of a written class's package is of its runtime package, so it extends a
     * base the module does not expose.
     */
    static final class Defined extends ClassLoader {

        private final Map<String, ClassFileImage> classes;

        Defined(Map<String, ClassFileImage> classes, ClassLoader parent) {
            super(parent);
            this.classes = classes;
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            ClassFileImage image = classes.get(name);
            if (image == null) {
                image = classes.get(name.replace('.', '/'));
            }
            if (image == null) {
                throw new ClassNotFoundException(name);
            }
            byte[] bytes = image.bytes();
            return defineClass(name, bytes, 0, bytes.length);
        }

        /**
         * The class {@code name}, defined from {@code bytes} the first time it is asked for. A name
         * the JVM wrote a class under is refused, since defining it here would stand in for that
         * class for every test that loads it.
         */
        synchronized Class<?> beside(String name, java.util.function.Supplier<byte[]> bytes) {
            if (classes.containsKey(name) || classes.containsKey(name.replace('.', '/'))) {
                throw new IllegalArgumentException(name + " is a class the JVM wrote");
            }
            Class<?> defined = findLoadedClass(name);
            if (defined != null) {
                return defined;
            }
            byte[] written = bytes.get();
            return defineClass(name, written, 0, written.length);
        }
    }
}
