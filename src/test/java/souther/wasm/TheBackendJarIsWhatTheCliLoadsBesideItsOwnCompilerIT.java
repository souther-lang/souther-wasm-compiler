package souther.wasm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.function.UnaryOperator;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import souther.compiler.command.Environment;
import souther.compiler.command.TargetCommand;
import souther.wasm.abi.RuntimeAbi;

/**
 * The jars the build wrote, read as the souther CLI reads them.
 *
 * <p>The CLI takes a jar holding {@code META-INF/souther/backend.properties} for a backend, loads
 * it beside its own compiler and runs the one command the jar itself provides. So the descriptor
 * says the jar is that, and a jar that holds it and provides no command is chosen and then
 * refused; two that hold it are refused as one backend installed twice. Every jar in the build
 * directory is read here, rather than the one meant to be the backend, because the jar nobody
 * meant to carry it is the one that goes wrong.
 */
class TheBackendJarIsWhatTheCliLoadsBesideItsOwnCompilerIT {

    private static final String DESCRIPTOR = "META-INF/souther/backend.properties";

    private static final Path BUILT = Path.of(System.getProperty("backend.built"));

    @Test
    void theDescriptorIsInOneJar() throws IOException {
        List<Path> jars = jars();
        assertThat(jars).as("the jars the build wrote").hasSizeGreaterThan(1);

        List<Path> described = jars.stream()
                .filter(TheBackendJarIsWhatTheCliLoadsBesideItsOwnCompilerIT::described).toList();

        assertThat(described).as("jars holding the descriptor").hasSize(1);
        assertThat(described.get(0).getFileName().toString()).endsWith("-cli.jar");
    }

    @Test
    void theDescriptorNamesTheTargetAndTheSoutherAsWritten() throws IOException {
        Path backend = backend();

        // Compared as text, as the CLI compares it: a value with whitespace around it, or a key
        // more, is refused there and so is refused here.
        assertThat(entry(backend, DESCRIPTOR)).isEqualTo(
                "name=wasm\nsouther.version=" + System.getProperty("backend.souther") + "\n");
    }

    @Test
    void theManifestSaysTheBackendsOwnRelease() throws IOException {
        try (JarFile jar = new JarFile(backend().toFile())) {
            Manifest manifest = jar.getManifest();
            assertThat(manifest.getMainAttributes().getValue("Implementation-Version"))
                    .isEqualTo(System.getProperty("backend.release"));
            assertThat(manifest.getMainAttributes().getValue("Class-Path"))
                    .as("a class path beside the jar, which the CLI refuses a backend for")
                    .isNull();
        }
    }

    /**
     * The compiler is the CLI's, so the jar holds no class but this backend's: one it held of
     * Souther's or of a library Souther runs with would be a copy the CLI never reads.
     */
    @Test
    void theJarHoldsNoClassButThisBackends() throws IOException {
        try (JarFile jar = new JarFile(backend().toFile())) {
            List<String> classes = jar.stream().map(JarEntry::getName)
                    .filter(name -> name.endsWith(".class")).toList();

            assertThat(classes).as("the backend's own classes").contains("souther/wasm/Main.class");
            assertThat(classes).allMatch(name -> name.startsWith("souther/wasm/"));
        }
    }

    /**
     * The command the CLI runs is the one the jar names as the provider of a
     * {@link TargetCommand}, and a class the jar holds.
     */
    @Test
    void theJarNamesTheCommandItHoldsAsTheOneItProvides() throws IOException {
        Path backend = backend();

        assertThat(entry(backend, "META-INF/services/" + TargetCommand.class.getName()).strip())
                .isEqualTo(Main.class.getName());
        try (JarFile jar = new JarFile(backend.toFile())) {
            assertThat(jar.getEntry(Main.class.getName().replace('.', '/') + ".class"))
                    .isNotNull();
        }
    }

    /**
     * Loaded as the CLI loads it, and run to the end: under a loader that has Souther's compiler
     * and nothing of this build, neither its classes nor what they read by name, the one command
     * the jar provides writes a module. What the command links and reads on the way is not all
     * there when it is made: the program is checked, lowered and linked against the runtime
     * module the jar carries, each reaching classes and that resource for the first time where it
     * runs. A jar missing one of them fails there and nowhere before. The module is named beside
     * the environment's directory, which is not the JVM's, so it is there only if the command
     * took its place from what it was handed.
     */
    @Test
    void theJarLoadedBesideSouthersCompilerWritesAModule(@TempDir Path directory)
            throws Exception {
        ByteArrayOutputStream printed = new ByteArrayOutputStream();

        int ended = compiled(backend(), directory, printed);

        assertThat(ended).as(printed.toString(StandardCharsets.UTF_8)).isZero();
        assertThat(Files.readAllBytes(directory.resolve("out/adding.wasm")))
                .as("a module, which begins with what every module begins with")
                .startsWith(0x00, 0x61, 0x73, 0x6d);
    }

    /**
     * A jar whose runtime is of another ABI, or that carries none, is a backend built wrong, and
     * the program it is handed is a right one. So the command does not answer as for a program
     * refused, nor say anything as one: what it found goes on to the command line as thrown, which
     * says it as a failure of its own with everything that caused it ({@link TargetCommand}).
     * Read off the jar as the CLI loads it, because the runtime a command links against is the one
     * its own jar carries, and a copy of it anywhere else is not the one that went wrong.
     */
    @Test
    void aJarBuiltWrongIsSaidAsTheBackendsOwnFailureAndNotAsTheProgramRefused(
            @TempDir Path room) throws Exception {
        Path anotherAbi = withRuntime(backend(), room.resolve("another-abi.jar"), runtime -> {
            byte[] answering = {0x04, 0x00, 0x41, (byte) RuntimeAbi.VERSION, 0x0b};
            int at = indexOf(runtime, answering);
            assertThat(at).as("where the runtime answers its ABI").isNotNegative();
            runtime[at + 3] = (byte) (RuntimeAbi.VERSION - 1);
            return runtime;
        });
        Path noRuntime = withRuntime(backend(), room.resolve("no-runtime.jar"), runtime -> null);

        for (var built : List.of(
                Map.entry(anotherAbi, "this runtime is ABI " + (RuntimeAbi.VERSION - 1)),
                Map.entry(noRuntime, "this build carries no runtime module"))) {
            Path directory = Files.createDirectories(
                    room.resolve(built.getKey().getFileName() + ".run"));
            ByteArrayOutputStream printed = new ByteArrayOutputStream();

            assertThatThrownBy(() -> compiled(built.getKey(), directory, printed))
                    .as(built.getKey().getFileName().toString())
                    .hasMessageContaining(built.getValue());
            assertThat(printed.toString(StandardCharsets.UTF_8))
                    .as("said by the command, as a program refused is").isEmpty();
            assertThat(directory.resolve("out/adding.wasm")).doesNotExist();
        }
    }

    /**
     * Loads {@code jar} as the CLI loads it and runs the one command it provides on a right
     * program, in {@code directory}, answering what the run answered and throwing what it threw.
     */
    private static int compiled(Path jar, Path directory, ByteArrayOutputStream printed)
            throws IOException {
        Files.writeString(directory.resolve("adding.sou"), """
                module calculation exposing ( add )

                behavior add : (a: Int, b: Int) -> Int

                let add (a, b) = a + b
                """);
        PrintStream out = new PrintStream(printed, true, StandardCharsets.UTF_8);
        Environment process = Environment.ofThisProcess();
        Environment environment = new Environment(process.variables(), process.properties(),
                directory, InputStream.nullInputStream(), out, out, false, process.today());

        Thread thread = Thread.currentThread();
        ClassLoader before = thread.getContextClassLoader();
        try (URLClassLoader loader = new URLClassLoader(new URL[] {jar.toUri().toURL()},
                new WithoutThisBuild(before))) {
            // As the CLI does it: the loader is the thread's from before the command is made.
            thread.setContextClassLoader(loader);
            try {
                List<ServiceLoader.Provider<TargetCommand>> provided =
                        ServiceLoader.load(TargetCommand.class, loader).stream().toList();
                assertThat(provided).as("the commands the jar provides").hasSize(1);
                TargetCommand command = provided.get(0).get();
                assertThat(command.getClass().getClassLoader()).as("what defined the command")
                        .isSameAs(loader);

                return command.run(List.of("-o", "out/adding.wasm", "adding.sou"), environment);
            } finally {
                thread.setContextClassLoader(before);
            }
        }
    }

    private static final String RUNTIME = "souther/wasm/runtime.wasm";

    /**
     * {@code jar} copied to {@code into} with its runtime module as {@code changed} answers it, or
     * without one where it answers null.
     */
    private static Path withRuntime(Path jar, Path into, UnaryOperator<byte[]> changed)
            throws IOException {
        boolean carried = false;
        try (JarFile from = new JarFile(jar.toFile());
                ZipOutputStream to = new ZipOutputStream(Files.newOutputStream(into))) {
            for (JarEntry entry : Collections.list(from.entries())) {
                byte[] held;
                try (InputStream in = from.getInputStream(entry)) {
                    held = in.readAllBytes();
                }
                if (entry.getName().equals(RUNTIME)) {
                    carried = true;
                    held = changed.apply(held);
                    if (held == null) {
                        continue;
                    }
                }
                to.putNextEntry(new ZipEntry(entry.getName()));
                to.write(held);
                to.closeEntry();
            }
        }
        assertThat(carried).as("the jar carries " + RUNTIME).isTrue();
        return into;
    }

    private static int indexOf(byte[] in, byte[] sought) {
        for (int i = 0; i <= in.length - sought.length; i++) {
            if (Arrays.equals(in, i, i + sought.length, sought, 0, sought.length)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * What the CLI has when it loads a backend: everything this build runs with but what this
     * backend writes, its classes and what they read by name, which are in the jar and nowhere
     * above it.
     */
    private static final class WithoutThisBuild extends ClassLoader {

        private static final String OWN = "souther.wasm.";

        private static final String PROVIDED = "META-INF/services/" + TargetCommand.class.getName();

        private final ClassLoader build;

        WithoutThisBuild(ClassLoader build) {
            super(null);
            this.build = build;
        }

        private static boolean own(String resource) {
            return resource.equals(PROVIDED) || resource.startsWith(OWN.replace('.', '/'));
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name.startsWith(OWN)) {
                throw new ClassNotFoundException(name);
            }
            return build.loadClass(name);
        }

        @Override
        public URL getResource(String name) {
            return own(name) ? null : build.getResource(name);
        }

        @Override
        public Enumeration<URL> getResources(String name) throws IOException {
            return own(name) ? Collections.emptyEnumeration() : build.getResources(name);
        }
    }

    private static Path backend() throws IOException {
        return jars().stream()
                .filter(TheBackendJarIsWhatTheCliLoadsBesideItsOwnCompilerIT::described)
                .findFirst().orElseThrow();
    }

    private static List<Path> jars() throws IOException {
        try (var listing = Files.list(BUILT)) {
            return listing.filter(path -> path.getFileName().toString().endsWith(".jar"))
                    .filter(Files::isRegularFile).sorted().toList();
        }
    }

    private static boolean described(Path jar) {
        try (JarFile archive = new JarFile(jar.toFile())) {
            return archive.getEntry(DESCRIPTOR) != null;
        } catch (IOException e) {
            throw new IllegalStateException(jar.toString(), e);
        }
    }

    private static String entry(Path jar, String name) throws IOException {
        try (JarFile archive = new JarFile(jar.toFile())) {
            ZipEntry entry = archive.getEntry(name);
            try (InputStream in = archive.getInputStream(entry)) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
        }
    }
}
