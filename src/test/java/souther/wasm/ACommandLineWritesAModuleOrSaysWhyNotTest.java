package souther.wasm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import souther.compiler.command.Environment;
import souther.wasm.link.TypedOffering;

/**
 * The command line, which is how this is reached from outside a build.
 *
 * <p>What it has to get right is not only the compile. A build that stopped must leave nothing
 * where the module would have been, and must say which kind of stop it was: a program the language
 * refuses is not the same as a program this backend does not write yet, and neither is a command
 * line that named no compile at all.
 */
class ACommandLineWritesAModuleOrSaysWhyNotTest {

    private static final String COUNTING = """
            module counting

            behavior doubled : (n: Int) -> Int

            let doubled (n) = n + n
            """;

    @Test
    void writesAModuleForTheSourcesItWasNamed(@TempDir Path room) throws IOException {
        Path source = Files.writeString(room.resolve("counting.sou"), COUNTING);
        Path into = room.resolve("out.wasm");

        Ran ran = run(source.toString(), "-o", into.toString());

        assertThat(ran.status()).isZero();
        assertThat(ran.said()).contains("wrote");
        assertThat(Files.readAllBytes(into)).startsWith(
                (byte) 0x00, (byte) 'a', (byte) 's', (byte) 'm');
    }

    /**
     * A path is written where the system takes it: a {@code ..} after a link steps out of where the
     * link leads, and the file its text would name with the {@code ..} dropped is left as it was.
     */
    @Test
    void writesWhereTheSystemTakesThePath(@TempDir Path room) throws IOException {
        Path source = Files.writeString(room.resolve("counting.sou"), COUNTING);
        Path work = Files.createDirectories(room.resolve("work"));
        Path other = Files.createDirectories(room.resolve("other/x"));
        try {
            Files.createSymbolicLink(work.resolve("link"), other);
        } catch (UnsupportedOperationException | IOException e) {
            assumeTrue(false, "symbolic links cannot be made here: " + e);
        }
        Path unnamed = Files.writeString(work.resolve("out.wasm"), "not named");

        Ran ran = run(source.toString(), "-o", work.resolve("link/../out.wasm").toString());

        assertThat(ran.status()).as(ran.complained()).isZero();
        assertThat(Files.readAllBytes(room.resolve("other/out.wasm"))).startsWith(
                (byte) 0x00, (byte) 'a', (byte) 's', (byte) 'm');
        assertThat(unnamed).hasContent("not named");
    }

    @Test
    void readsADirectoryForWhatIsUnderIt(@TempDir Path room) throws IOException {
        Files.createDirectories(room.resolve("deep"));
        Files.writeString(room.resolve("deep/counting.sou"), COUNTING);
        Files.writeString(room.resolve("deep/greeting.sou"), """
                module greeting

                behavior hello : (name: String) -> String

                let hello (name) = String.append("hello ", name)
                """);
        Files.writeString(room.resolve("deep/notes.txt"), "not a source");
        Path into = room.resolve("out.wasm");

        Ran ran = run(room.toString(), "-o", into.toString());

        assertThat(ran.status()).isZero();
        assertThat(ran.said()).contains("2 sources");
    }

    @Test
    void namesALoneSourceWithNoHeaderAfterItsFile(@TempDir Path room) throws IOException {
        Path source = Files.writeString(room.resolve("counting.sou"), """
                behavior doubled : (n: Int) -> Int

                let doubled (n) = n + n
                """);
        Path offers = room.resolve("counting.wit");

        Ran ran = run(source.toString(), "-o", room.resolve("out.wasm").toString(),
                "--wit", offers.toString());

        // A single file may leave its header out and is the module its file names, as
        // `souther compile` takes it.
        assertThat(ran.complained()).isEmpty();
        assertThat(ran.status()).isZero();
        assertThat(Files.readString(offers)).contains("package souther:program-counting@0.1.0 {");
    }

    @Test
    void refusesALinkUnderADirectoryRatherThanReadingWhatItPointsAt(@TempDir Path room)
            throws IOException {
        Path tree = Files.createDirectories(room.resolve("tree"));
        Files.writeString(tree.resolve("counting.sou"), COUNTING);
        Path elsewhere = Files.writeString(room.resolve("elsewhere.txt"), """
                module linked

                behavior one : (n: Int) -> Int

                let one (n) = 1
                """);
        Files.createSymbolicLink(tree.resolve("linked.sou"), elsewhere);
        Path into = room.resolve("out.wasm");

        Ran ran = run(tree.toString(), "-o", into.toString());

        // What a link points at may never have been meant as a source, and a report quotes the
        // source it is about.
        assertThat(ran.status()).isEqualTo(2);
        assertThat(ran.complained()).contains("linked.sou");
        assertThat(into).doesNotExist();
    }

    @Test
    void writesAComponentWhereOneIsAskedFor(@TempDir Path room) throws IOException {
        Path source = Files.writeString(room.resolve("counting.sou"), COUNTING);
        Path core = room.resolve("core.wasm");
        Path component = room.resolve("component.wasm");

        run(source.toString(), "-o", core.toString());
        run(source.toString(), "-o", component.toString(), "--component");

        // A component says which layer it is where a core module says nothing.
        assertThat(Files.readAllBytes(core)[6]).isEqualTo((byte) 0x00);
        assertThat(Files.readAllBytes(component)[6]).isEqualTo((byte) 0x01);
    }

    @Test
    void writesWhatTheProgramOffersWhereOneIsAskedFor(@TempDir Path room) throws IOException {
        Path source = Files.writeString(room.resolve("counting.sou"), """
                module counting

                behavior doubled : (n: Int) -> Int

                let doubled (n) = n + n

                behavior withVat : (n: Int) -> String

                let withVat (n) = String.fromDecimal(Decimal.fromInt(n) * 1.10m)
                """);
        Path offers = room.resolve("counting.wit");

        Ran ran = run(source.toString(), "-o", room.resolve("out.wasm").toString(),
                "--wit", offers.toString());

        assertThat(ran.status()).isZero();
        assertThat(Files.readString(offers))
                .contains("package souther:program-counting@0.1.0 {")
                .contains("interface %doubled {")
                .contains("record ended { reason: u32, descriptor: u32, aux0: u64, aux1: u64, "
                        + "said: option<string>, invalid-answer: option<invalid-answer> }")
                .contains("call: func(arguments: string) -> result<string, ended>;")
                .contains("export souther:program-counting/%doubled@0.1.0;")
                .contains("export souther:program-counting/%with-vat@0.1.0;");
    }

    @Test
    void saysWhatAProgramHasToBeGivenBesideWhatItOffers(@TempDir Path room) throws IOException {
        Path source = Files.writeString(room.resolve("rates.sou"), """
                module rates

                behavior today : (pair: String) -> Decimal

                behavior priced : (n: Decimal) -> Decimal depends on today

                let priced (n, today) = n * today("JPY")
                """);
        Path offers = room.resolve("rates.wit");

        Ran ran = run(source.toString(), "-o", room.resolve("out.wasm").toString(),
                "--wit", offers.toString());

        // Whoever generates bindings against this owes an answer for `today`, and nothing else
        // says so before a call goes looking for one.
        assertThat(ran.status()).isZero();
        assertThat(Files.readString(offers))
                .contains("package souther:reached-rates@0.1.0 {")
                .contains("import souther:reached-rates/%today@0.1.0;")
                .contains("export souther:program-rates/%priced@0.1.0;");
    }

    @Test
    void offersTheSameThingWhetherAComponentIsWrittenOrNot(@TempDir Path room) throws IOException {
        Path source = Files.writeString(room.resolve("counting.sou"), COUNTING);
        Path fromCore = room.resolve("core.wit");
        Path fromComponent = room.resolve("component.wit");

        run(source.toString(), "-o", room.resolve("a.wasm").toString(),
                "--wit", fromCore.toString());
        run(source.toString(), "-o", room.resolve("b.wasm").toString(), "--component",
                "--wit", fromComponent.toString());

        // What a program offers is the program's, not the shape it was written in.
        assertThat(Files.readString(fromCore)).isEqualTo(Files.readString(fromComponent));
    }

    @Test
    void writesATypedComponentAndWhatItOffersWhereOneIsAskedFor(@TempDir Path room)
            throws IOException {
        Path source = Files.writeString(room.resolve("counting.sou"), COUNTING);
        Path component = room.resolve("component.wasm");
        Path offers = room.resolve("counting.wit");

        Ran ran = run(source.toString(), "-o", component.toString(), "--component",
                "--component-abi", "typed", "--wit", offers.toString());

        assertThat(ran.status()).isZero();
        assertThat(Files.readAllBytes(component)[6]).isEqualTo((byte) 0x01);
        assertThat(Files.readString(offers))
                .contains("package souther:typed-program-counting@" + TypedOffering.VERSION + " {")
                .contains("export souther:typed-program-counting/")
                .doesNotContain("souther:program");
    }

    @Test
    void offersTheSameTypedThingWhetherAComponentIsWrittenOrNot(@TempDir Path room)
            throws IOException {
        Path source = Files.writeString(room.resolve("counting.sou"), COUNTING);
        Path fromCore = room.resolve("core.wit");
        Path fromComponent = room.resolve("component.wit");

        run(source.toString(), "-o", room.resolve("a.wasm").toString(),
                "--component-abi", "typed", "--wit", fromCore.toString());
        run(source.toString(), "-o", room.resolve("b.wasm").toString(), "--component",
                "--component-abi", "typed", "--wit", fromComponent.toString());

        assertThat(Files.readString(fromCore)).isEqualTo(Files.readString(fromComponent));
    }

    @Test
    void crossesInJsonWhereNoAbiIsNamed(@TempDir Path room) throws IOException {
        Path source = Files.writeString(room.resolve("counting.sou"), COUNTING);
        Path unnamed = room.resolve("a.wasm");
        Path named = room.resolve("b.wasm");

        run(source.toString(), "-o", unnamed.toString(), "--component");
        run(source.toString(), "-o", named.toString(), "--component", "--component-abi", "json");

        assertThat(Files.readAllBytes(named)).isEqualTo(Files.readAllBytes(unnamed));
    }

    @Test
    void refusesAComponentAbiItHasNothingToSayOf(@TempDir Path room) throws IOException {
        Path source = Files.writeString(room.resolve("counting.sou"), COUNTING);
        Path into = room.resolve("out.wasm");

        Map<String, String[]> lines = Map.of(
                "nothing here writes one", new String[] {
                    source.toString(), "-o", into.toString(), "--component-abi", "typed"},
                "no such component ABI: binary", new String[] {
                    source.toString(), "-o", into.toString(), "--component",
                    "--component-abi", "binary"},
                "--component-abi names no ABI", new String[] {
                    source.toString(), "-o", into.toString(), "--component",
                    "--component-abi"},
                "--component-abi is given more than once", new String[] {
                    source.toString(), "-o", into.toString(), "--component",
                    "--component-abi", "typed", "--component-abi", "json"});
        lines.forEach((said, arguments) -> {
            Ran ran = run(arguments);
            assertThat(ran.status()).describedAs(String.join(" ", arguments)).isEqualTo(2);
            assertThat(ran.complained()).describedAs(String.join(" ", arguments)).contains(said);
        });
        assertThat(into).doesNotExist();
    }

    @Test
    void compilesAProgramWhoseExamplesAreCheckedByRunningThem(@TempDir Path room)
            throws IOException {
        Files.writeString(room.resolve("shipping.sou"), """
                module shipping

                behavior fee : (total: Int) -> Int

                let fee (total) = if total >= 5000 then 0 else 500
                """);
        Files.writeString(room.resolve("shipping.examples.sou"), """
                examples for shipping

                example fee
                    | "five thousand is free" : (5000) -> 0
                    | "under it is five hundred" : (4999) -> 500
                """);
        Path into = room.resolve("out.wasm");

        // An example is checked by running it, so the compile this reads a program through needs
        // the runtime those rows call. What this cannot see is whether the jar carries it: a test
        // runs with the whole build's classpath either way. The build asks that of the jar.
        Ran ran = run(room.toString(), "-o", into.toString());

        assertThat(ran.complained()).isEmpty();
        assertThat(ran.status()).isZero();
        assertThat(into).exists();
    }

    /**
     * A row is held to the step limit among the properties of the run, and not to the JVM's. The
     * JVM running this names none, so a check that read it in place of the run's would let the row
     * come back in both runs below.
     */
    @Test
    void holdsARowToTheStepLimitItsRunNames(@TempDir Path room) throws IOException {
        Path source = Files.writeString(room.resolve("limits.sou"), """
                module limits

                data N = Int
                data Out = Int

                partial let spin (n: Int): Int = if n == 0 then 0 else spin(n - 1)

                behavior run : (n: N) -> Out constructs Out

                let run (n) = Out(spin(n.value))

                example run
                  | "counts down": (N(200)) -> Out(0)
                """);

        Ran spare = run(Map.of(), source.toString(), "-o", room.resolve("spare.wasm").toString());
        assertThat(spare.complained()).describedAs("the control: with steps to spare").isEmpty();
        assertThat(spare.status()).isZero();

        Ran held = run(Map.of("souther.example.step.limit", "100"), source.toString(), "-o",
                room.resolve("held.wasm").toString());
        assertThat(held.status()).isNotZero();
        assertThat(held.complained()).contains("E1910");
    }

    @Test
    void saysWhereARefusedProgramIsWrittenAndQuotesIt(@TempDir Path room) throws IOException {
        Path source = Files.writeString(room.resolve("bad.sou"), """
                module bad

                behavior x : (n: Int) -> Int

                let x (n) = n + missing
                """);

        Ran ran = run(source.toString(), "-o", room.resolve("out.wasm").toString());

        // A line and a column are what a text is laid out as, so what the compile answers with
        // carries neither and this command works them out from the text it read. Said as the file,
        // the place in it and the line itself: a reader given the sentence alone has to go looking
        // for which of the sources it was about.
        assertThat(ran.complained())
                .contains("E1023")
                .contains("bad.sou:5:17")
                .contains("let x (n) = n + missing");
    }

    @Test
    void quotesTheSourceTheReportIsAboutAndNotAnotherOneCompiledBesideIt(@TempDir Path room)
            throws IOException {
        Files.writeString(room.resolve("a.sou"), """
                module a

                behavior fine : (n: Int) -> Int

                let fine (n) = n + 1
                """);
        Files.writeString(room.resolve("b.sou"), """
                module b

                behavior broken : (n: Int) -> Int

                let broken (n) = n + missing
                """);

        Ran ran = run(room.toString(), "-o", room.resolve("out.wasm").toString());

        // Which source a report is about is the one it names, and this command knows its sources
        // by the position each was handed over in. Read off anything else — the first file, the
        // only one that failed to read — and a caret lands in a text the report says nothing
        // about, at numbers belonging to a line the author never wrote there.
        assertThat(ran.complained())
                .contains("b.sou:5:22")
                .contains("let broken (n) = n + missing")
                .doesNotContain("a.sou")
                .doesNotContain("let fine (n) = n + 1");
    }

    @Test
    void quotesTwoSourcesOfOneNameEachUnderTheDirectoryThatTellsThemApart(@TempDir Path room)
            throws IOException {
        Files.createDirectories(room.resolve("a"));
        Files.createDirectories(room.resolve("b"));
        Files.writeString(room.resolve("a/model.sou"), """
                module first

                behavior x : (n: Int) -> Int

                let x (n) = n + missingInA
                """);
        Files.writeString(room.resolve("b/model.sou"), """
                module second

                behavior y : (n: Int) -> Int

                let y (n) = n + missingInB
                """);

        Ran ran = run(room.toString(), "-o", room.resolve("out.wasm").toString());

        // Two sources a reader would both call model.sou are told apart by as much of the path as
        // it takes, and each line is quoted under the name of the source it came from. Names and
        // texts worked out apart from the ids the compile gave them would put a line under the
        // other file's name.
        String a = Path.of("a", "model.sou").toString();
        String b = Path.of("b", "model.sou").toString();
        assertThat(ran.status()).isEqualTo(1);
        assertThat(quotedUnder(ran.complained(), a + ":5:17")).contains("n + missingInA")
                .doesNotContain("missingInB");
        assertThat(quotedUnder(ran.complained(), b + ":5:17")).contains("n + missingInB")
                .doesNotContain("missingInA");
    }

    /** What a report says from the header naming {@code place} up to the next report's header. */
    private static String quotedUnder(String said, String place) {
        int at = said.indexOf(place);
        assertThat(at).as("a report at " + place + " in\n" + said).isNotNegative();
        int next = said.indexOf("\n-- ", at);
        return said.substring(at, next < 0 ? said.length() : next);
    }

    @Test
    void refusesADirectoryItCannotReadAllOfRatherThanCompilingWhatItCould(@TempDir Path room)
            throws IOException {
        Path tree = Files.createDirectories(room.resolve("project"));
        Files.createDirectories(tree.resolve("public"));
        Files.writeString(tree.resolve("public/counting.sou"), COUNTING);
        Path closed = Files.createDirectories(tree.resolve("private"));
        Files.writeString(closed.resolve("hidden.sou"), """
                module hidden

                behavior one : (n: Int) -> Int

                let one (n) = 1
                """);
        Path into = room.resolve("out.wasm");
        Set<PosixFilePermission> had;
        try {
            had = Files.getPosixFilePermissions(closed);
        } catch (UnsupportedOperationException e) {
            assumeTrue(false, "permissions cannot be taken away here: " + e);
            return;
        }
        Files.setPosixFilePermissions(closed, Set.of());
        Ran ran;
        try {
            assumeFalse(Files.isReadable(closed), "this process reads a directory with no permissions");
            ran = run(tree.toString(), "-o", into.toString());
        } finally {
            Files.setPosixFilePermissions(closed, had);
        }

        // Nothing need import hidden, so what could be read compiles. A module written from it is a
        // program nobody named.
        assertThat(ran.status()).isEqualTo(2);
        assertThat(ran.complained()).contains("private");
        assertThat(into).doesNotExist();
    }

    @Test
    void leavesNothingWhereTheModuleWouldHaveGoneWhenTheLanguageRefuses(@TempDir Path room)
            throws IOException {
        Path source = Files.writeString(room.resolve("bad.sou"), """
                module bad

                behavior x : (n: Int) -> Int

                let x (n) = n +
                """);
        Path into = room.resolve("out.wasm");

        Ran ran = run(source.toString(), "-o", into.toString());

        assertThat(ran.status()).isEqualTo(1);
        assertThat(ran.complained()).contains("E2302");
        assertThat(into).doesNotExist();
    }

    @Test
    void saysWhichKindOfStopItWasWhenThisBackendIsTheOneRefusing(@TempDir Path room)
            throws IOException {
        Path source = Files.writeString(room.resolve("quoting.sou"), """
                module quoting

                behavior price : (n: Int) -> Int

                behavior quote : (n: Int) -> Int
                    depends on price
                """);
        Path into = room.resolve("out.wasm");

        // A behavior with what it depends on and no body is one whose body nobody has written
        // yet, which the language takes and this backend has nothing to write for.
        Ran ran = run(source.toString(), "-o", into.toString());

        assertThat(ran.status()).isEqualTo(1);
        assertThat(ran.complained()).contains("this backend does not write that yet")
                .contains("quote is not written");
        assertThat(into).doesNotExist();
    }

    /**
     * A program Souther takes and an interface cannot name — two modules one package would call
     * by one interface — is refused by every way of writing it that writes an interface, and by
     * none that does not: a core module names no interface.
     *
     * <p>Where it is refused is before anything is lowered: the program also holds a behavior this
     * backend does not write yet, which is found only by lowering it. Every way that writes an
     * interface says the program is refused for its names, and so never got to lowering; the core
     * module, held to no interface, gets there and says it is not written yet.
     */
    @Test
    void refusesWhatAnInterfaceCannotNameBeforeLoweringAndOnlyWhereOneIsWritten(@TempDir Path room)
            throws IOException {
        Path first = Files.writeString(room.resolve("dotted.sou"), """
                module shared.money

                behavior one : (n: Int) -> Int

                behavior price : (n: Int) -> Int

                behavior quote : (n: Int) -> Int
                    depends on price

                let one (n) = n
                """);
        Path second = Files.writeString(room.resolve("underscored.sou"), """
                module shared_money

                behavior two : (n: Int) -> Int

                let two (n) = n
                """);
        Path into = room.resolve("out.wasm");
        Path offers = room.resolve("out.wit");
        List<String> sources = List.of(first.toString(), second.toString(), "-o", into.toString());

        for (List<String> writing : List.of(
                List.of("--wit", offers.toString()),
                List.of("--component"),
                List.of("--component", "--component-abi", "typed"),
                List.of("--wit", offers.toString(), "--component-abi", "typed"))) {
            List<String> line = new ArrayList<>(sources);
            line.addAll(writing);

            Ran ran = run(line.toArray(String[]::new));

            assertThat(ran.status()).describedAs(String.join(" ", writing)).isEqualTo(1);
            assertThat(ran.complained()).describedAs(String.join(" ", writing))
                    .contains("to both the module shared.money and the module shared_money")
                    .doesNotContain("does not write that yet");
            assertThat(into).describedAs(String.join(" ", writing)).doesNotExist();
            assertThat(offers).describedAs(String.join(" ", writing)).doesNotExist();
        }

        Ran core = run(sources.toArray(String[]::new));

        assertThat(core.status()).isEqualTo(1);
        assertThat(core.complained()).contains("this backend does not write that yet")
                .doesNotContain("to both the module");
        assertThat(into).doesNotExist();
    }

    @Test
    void saysWhatToTypeWhenTheCommandLineNamesNoCompile(@TempDir Path room) throws IOException {
        Path source = Files.writeString(room.resolve("counting.sou"), COUNTING);

        // Each of these is a different mistake, and none of them is a program being refused, so
        // none of them answers with what a refused program answers with.
        for (String[] arguments : new String[][] {
            {source.toString()},
            {"-o", room.resolve("out.wasm").toString()},
            {source.toString(), "-o"},
            {source.toString(), "-o", room.resolve("out.wasm").toString(), "--fast"},
            {source.toString(), "-o", room.resolve("out.wasm").toString(), "--wit"},
            {room.resolve("nothing-here.sou").toString(), "-o",
                    room.resolve("out.wasm").toString()},
        }) {
            Ran ran = run(arguments);
            assertThat(ran.status()).describedAs(String.join(" ", arguments)).isEqualTo(2);
        }
    }

    @Test
    void saysWhichPartOfTheCommandWasLeftOut(@TempDir Path room) throws IOException {
        Path source = Files.writeString(room.resolve("counting.sou"), COUNTING);

        assertThat(run(source.toString()).complained())
                .contains("-o is required")
                .doesNotContain("nothing named to compile");
        assertThat(run("-o", room.resolve("out.wasm").toString()).complained())
                .contains("nothing named to compile")
                .doesNotContain("-o is required");
        assertThat(run().complained())
                .contains("nothing named to compile")
                .contains("-o is required");
    }

    @Test
    void saysEveryPartThatIsWrongAndNotOnlyTheFirst(@TempDir Path room) throws IOException {
        Path source = Files.writeString(room.resolve("counting.sou"), COUNTING);

        Ran ran = run(source.toString(), "--fast", "--wit");

        assertThat(ran.status()).isEqualTo(2);
        assertThat(ran.complained())
                .contains("no such option: --fast")
                .contains("--wit names no file")
                .contains("-o is required");
    }

    // An option that names a file, followed by another option, left the file out: what came next
    // is not taken for the file, nor is the option it is lost.
    @Test
    void takesNoOptionForTheFileAnOptionNames(@TempDir Path room) throws IOException {
        Path source = Files.writeString(room.resolve("counting.sou"), COUNTING);

        for (String[] arguments : new String[][] {
            {source.toString(), "-o", "--component"},
            {source.toString(), "-o", room.resolve("out.wasm").toString(), "--wit", "--component"},
        }) {
            Ran ran = run(arguments);
            assertThat(ran.status()).describedAs(String.join(" ", arguments)).isEqualTo(2);
            assertThat(ran.complained()).describedAs(String.join(" ", arguments))
                    .containsPattern("(-o|--wit) names no file");
        }
        assertThat(Path.of("--component")).doesNotExist();
        assertThat(room.resolve("out.wasm")).doesNotExist();
    }

    @Test
    void refusesAFileNamedTwiceRatherThanWritingOneOfThem(@TempDir Path room) throws IOException {
        Path source = Files.writeString(room.resolve("counting.sou"), COUNTING);
        Path first = room.resolve("a.wasm");
        Path second = room.resolve("b.wasm");

        for (String[] arguments : new String[][] {
            {source.toString(), "-o", first.toString(), "-o", second.toString()},
            {source.toString(), "-o", first.toString(), "--wit", room.resolve("a.wit").toString(),
                "--wit", room.resolve("b.wit").toString()},
        }) {
            Ran ran = run(arguments);
            assertThat(ran.status()).describedAs(String.join(" ", arguments)).isEqualTo(2);
            assertThat(ran.complained()).describedAs(String.join(" ", arguments))
                    .contains("is given more than once");
        }
        assertThat(first).doesNotExist();
        assertThat(second).doesNotExist();
    }

    @Test
    void saysSoRatherThanWritingAnEmptyModuleWhenNothingNamedIsASource(@TempDir Path room)
            throws IOException {
        Files.writeString(room.resolve("notes.txt"), "not a source");
        Path into = room.resolve("out.wasm");

        Ran ran = run(room.toString(), "-o", into.toString());

        assertThat(ran.status()).isEqualTo(2);
        assertThat(ran.complained()).contains("nothing to compile");
        assertThat(into).doesNotExist();
    }

    /** What one run said, complained and answered with. */
    private record Ran(int status, String said, String complained) {
    }

    private static Ran run(String... arguments) {
        return run(Map.of(), arguments);
    }

    /** As above, in a run whose properties also hold {@code properties}. */
    private static Ran run(Map<String, String> properties, String... arguments) {
        ByteArrayOutputStream said = new ByteArrayOutputStream();
        ByteArrayOutputStream complained = new ByteArrayOutputStream();
        Map<String, String> given = new HashMap<>(properties);
        given.put("user.home", System.getProperty("user.home"));
        int status = new Main().run(List.of(arguments), new Environment(Map.of(), given, Path.of(""),
                InputStream.nullInputStream(),
                new PrintStream(said, true, StandardCharsets.UTF_8),
                new PrintStream(complained, true, StandardCharsets.UTF_8), false,
                LocalDate.EPOCH));
        return new Ran(status, said.toString(StandardCharsets.UTF_8),
                complained.toString(StandardCharsets.UTF_8));
    }
}
