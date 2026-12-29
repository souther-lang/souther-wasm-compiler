# souther-wasm-compiler

Compiles a checked Souther program to a WebAssembly module.

A behavior becomes an export that takes JSON and answers JSON. The values in between live in
linear memory, in an arena the caller pops after every call, so the output runs wherever core wasm
runs rather than only where a garbage collector and a component runtime do.

## What stays compatible

Compatibility is kept at the boundaries this compiler offers the ones who use what it makes:

- the command line: its arguments, its exit status, and the files it writes (below, under
  "Running it");
- the JavaScript package `@souther-lang/wasm` (`packages/wasm`);
- what a module it writes holds a host to: the host contract and its ABI version, which the
  module's `souther:abi` section says as four bytes, little-endian, the
  `souther:surface` section and its version, and the interfaces a component exports and imports
  (a package for each module under `souther:program-*`, `souther:decode-*` and
  `souther:reached-*`, all at the one version `0.1.0`), and those of a typed one
  (`souther:typed-types/*`, and a package for each module under `souther:typed-program-*`,
  `souther:typed-decode-*` and `souther:typed-reached-*`, all at the one version `0.3.0`).

Each of these that has a version moves it when it changes, and its tests fail where it changes
without moving.

A version says what a reader of it can rely on, and the ABI's says it of the runtime a module
carries, not of the JSON a behavior takes and answers. Raising it keeps what goes in and comes out
of a call as it was; what it changes is which glue reads the module. `@souther-lang/wasm` reads
modules of the one ABI it was released with and refuses any other when it loads one, rather than
reading it as this one: a module written by an earlier compiler is read by the glue released with
that compiler. It reads which ABI a module is from its `souther:abi` section, before running
anything of the module, and refuses one with no such section as written by a compiler older than
the section. The ABI went from 15 to 16 when a descriptor came to say where a value lies when it
crosses typed; a JSON call answers what it answered under 15.

The Java classes here are how this compiler is written, and none of them is offered to a caller. A
`public` declaration is one another package of this compiler uses; it is not a Java API, and
changing or removing it breaks nothing anyone was offered.

## What it reads

`CheckedProgram` and what is reachable from it, and nothing else of the Souther compiler. Anything
this needs that the program API does not carry is a question for Souther rather than something to
reach around, so it is raised there.

## The two halves

The kernels a Souther program calls — string, map, set, list, temporal, decimal, rational, int —
are written in Rust under `runtime/` and compiled to wasm ahead of time. The compiled module is carried in
`src/main/resources` and every build links against that copy, so building this project needs no
Rust toolchain. Changing the runtime does: rebuild it with

    runtime/build.sh

which needs Docker. What the runtime compiles to depends on the machine as well as the source: a
dependency with a build script is hashed by Cargo with the host's triple, and the order the linker
lays functions out in follows the hashes. CI requires the carried module to be what the source
builds and builds it on x86-64 Linux, so the script builds there too, in the Rust image of the
toolchain `rust-toolchain.toml` names. `cd runtime && cargo build --release` still builds a runtime
that works, for trying a change, and is the one to replace before committing.

What a string means is not written here. Its order, its length, its case, its canonical form,
which characters are white space, which text is a day or a moment, and which strings a pattern
accepts are rules Souther shares with Raoh, and
[notation-199x](https://github.com/raoh-project/notation-199x) implements them once per language.
Souther's own runtime takes the Java artifact, and the runtime here takes the Rust crate, so the two
backends answer from one account. A pattern is the one rule that crosses between them: the checker
settles what it means, the Java half writes the machine that meaning is run as as an image with the
Java artifact, and the runtime reads the image back with the crate. This build takes the Java
artifact from souther-compiler and names no version of it. Each implementation of the library is
released and numbered on its own, so the crate's number is not held to the artifact's:
`TheRuntimeIsBuiltWithOneReleaseOfNotationTest` holds `runtime/Cargo.lock` to one release of the
crate from crates.io, and the tests that run a pattern through the runtime hold what it reads to
what the Java half writes.

What an amount or an exact quotient is is not written here either. What a `Decimal` is and what
each operation on one answers, including the widest whole number one holds, and what a `Rational`
is — its one form, the four operations, the order and the rounding, none of which builds the power
of ten a `Decimal`'s scale names — are `souther-exact` in
[souther-runtime-rs](https://github.com/souther-lang/souther-runtime-rs), which the native backend's
runtime reads too. The runtime takes it pinned to a commit in `runtime/Cargo.toml`, and what is here is
the cell each is kept in, how text is read into a `Decimal`, and what a failure ends the call as.

What a `String` is and what JSON is are not written here either. `souther-text`, from the same
repository and commit, is the one way text from outside becomes a string, the order and length of
text, and what each operation of the `String` module answers, measured before it is built.
`souther-json-syntax` is which bytes are one document and the events it is written as, how a number
reads as an `Int`, and how a step of a JSON Pointer is written. Both are what the native backend's
runtime answers with. What is here is the cell a string or a document is kept in, and what a
refusal ends the call as.

The crates allocate, and this runtime has no allocator of its own beyond the arena, so the arena is
what they allocate from. Nothing is given back one allocation at a time; what a call made goes back
with the arena.

The Java half emits the program's own functions and links them onto that module. Placing them reads
no runtime code body — only the section framing, the exports, and the constants a global or a
segment offset is written with. Once they are placed, the link leaves out every function nothing
reaches: the runtime carries every kernel and a program calls a few. That walk reads which function
each call in a body names and copies everything else as it is, so what the Rust toolchain emits
inside a function is still not something this project has to model beyond how an instruction is
encoded. What is left is mostly the data the text rules read, which a fold over a list links to in
about 150 KB.

## The host contract

Taken from [rontolisp](https://github.com/making/rontolisp), so a host that already drives a
rontolisp module drives this one the same way: strings cross as a pointer and a length into the
exported memory, buffers come from `__ronto_alloc`, and a caller brackets a call with
`__ronto_alloc_mark` and `__ronto_alloc_reset`. An export that answers a string answers a live
pointer into the arena, so the reset comes after the bytes have been read out. Of the runtime, a
linked module exports what a host calls and nothing else; the rest is the link's to call.

A behavior this program holds no implementation for is reached the same way whichever of the two
reasons it is — the caller supplies it, or another build already did — because to a caller reaching
in they are the same call, and only one of them has an artifact to be found somewhere. A call out
carries a number rather than a name, and which behavior each number is, is in the module — on the
surface below, as the behavior's `reachOut`, beside its `implementation`, which says which of the two
reasons it is. In the module rather than beside it, so a caller holding one cannot be handed the
wrong other.

The call out is `souther.host_call(number, at, length) -> i64`, the arguments being one JSON array.
A host runs what it supplied for that number once, takes room for the encoded answer from
`__ronto_alloc`, writes it there, and answers where it is in the low half and its length in the
high half. The room is in the arena of the call that reached out, so it goes with that call's reset.

The answer is read as the type the behavior declares, its rules included, as an argument is. An
answer that is not a value of that type is the host's contract broken rather than the caller's
arguments, so it ends the call with reason 13 and nothing of the body runs on it. The record's
`aux0` points at the behavior's name, as its export is named, and `aux1` at what the reading found,
written as a refused call's issues are, at paths from the answer's root; each is where it is in the
low half and how long in the high half. The name is in static memory, and the issues are in the
arena, there until the reset.

What a caller writes code against is in the module too. `souther:surface` is one JSON object: each
module's behaviors, with the export each is called through, who answers it (`here`, `injected`,
`unwritten` or `elsewhere`), the number a call out carries for one the program reaches out for, the
names and types of what it takes and the type it answers — an
answer nobody named as both its `members`, the union as it was written, and its `crossing`, the
leaves those descend to and the form they travel in, because the leaves alone are a union nobody
wrote; and every
declaration those name, with every one the program's modules declare whether or not a behavior names
it. A product says its fields, a newtype the type it is written as, a sum its cases and the form they
travel in (a bare tag, or the tag under one key and a wrapped case under another), and the first two
the rules a value is held to, by name and in the order a failure is decided in. What a rule says is
not there: a caller is told a value broke one, and checking it again in the caller's language would
be the rule written twice. A behavior that declares what its answer keeps (`ensures`) says so the
same way, under `ensures`: whether the module holds it where its body answers (`callee`) or where a
host's answer crosses in (`crossing`), and each rule by its name and the case it is held of. Every
answer goes through those rules before a caller sees it, and one that breaks a rule ends the call
as `ENSURES_NOT_HELD`. An `option` is where absence is written, and where it stands says how — a
field leaves its key out, and an element or a map's value writes `null`. The object carries a
`version`, which moves when what it says is read differently, and a reader refuses a version it
does not read rather than reading it as one it does: the JavaScript glue refuses a module whose
surface or runtime ABI is not the one it was written for, and a link refuses a runtime of another
ABI.

A value of a type can also be read on its own, outside any behavior — what a form checks one field
against before there is a whole call to make. `__souther_decode(number, pointer, length)` reads the
JSON at the pointer as the type the number names, its rules included, and answers what a behavior's
export answers: `{"value": ...}` or `{"issues": [...]}`, the paths starting at the root. Which types
it reads, and under which number, is a declaration's `decode` on the surface, and only a type a
module of the program declares and publishes has one; one a module keeps is on the surface and is not
offered. The numbers are the module's own. A caller looks a type up by its module and name when it
loads the module and does not carry the number to another, so a module built later that numbers its
types differently is never read under an old one. A number the module gives no type ends the call,
as `NO_SUCH_TYPE`, because it is the caller misusing the module and not a document written wrong.

What a host hands in is held to being a JSON text before anything reads it: the run lies in the
module's memory, its strings are UTF-8, and no object names a member twice. Text that is not is no
document, and ends the call as 3, as text that is not JSON does. Two member names that are one key
of a map once read — a composed and a decomposed string, a moment written to three places and to
six — are refused as `duplicate_key` at the name written later, as the JVM's boundary refuses them.
A path is a JSON pointer as RFC 6901 writes one, so `/` and `~` in a key are written `~1` and `~0`.

What the boundary will not read is answered with Raoh's issues, as the language says it is (spec
§decoder-error): each a `path`, a `code`, the `messageKey` that says which of the code's
constraints it was, and the `meta` that constraint carries. A newtype's clause that is a standard
constraint is reported as that constraint — `String.matches` as `invalid_format` with its
`pattern`, a bound as `out_of_range` under `out_of_range.minimum` — and any other clause as
`invariant_violation` naming its `module`, its `type` and, where it has one, its `clause`. Which
issue a value comes to is the language's and not a backend's, so it is written down once, in
[`conformance/issues`](conformance/issues), and this backend and the JVM's are each held to it.

What Souther adds is a way to say why a call ended without a value. An abort writes a fixed-width
record outside the arena and traps. The reason and the words beside it are there after the reset;
text a word points at is too where it is in static memory, and is not where it is in the arena, as
13's issues are, so a host reads that before it resets. The record carries a generation, so a caller that snapshots it
before the call can tell a Souther abort from an ordinary wasm fault. A host whose supplied
functions call the module again keeps the last generation it has told a caller of instead, since
a call that ended inside the host's answer has moved the generation on before the waiting call
traps; the innermost call that ended always reads the record first.

A panic in the runtime ends the call as 7, with the record written, as every other state the
runtime's code holds cannot happen does.

`souther.wasm.abi.RuntimeAbi` writes all of this down, and the tests beside it run the module
rather than trusting the writing. What the module is called by is held to
`src/test/resources/souther/wasm/abi/surface-v<N>.txt`, and every number and word what crosses is
laid out by — the record's fields, each cell's tag and words, a descriptor's, a typed call's, the
answer's text — to `layout-v<N>.txt`, each named for the ABI version, so neither moves without it.

## As a component

`--component` wraps the same core module as a WebAssembly component. A Souther
module becomes a package and a behavior an interface in it, whose one function is `call`:

    world root {
      export souther:program-counting/doubled@0.1.0;
    }
    package souther:program-counting@0.1.0 {
      interface doubled {
        record invalid-answer { behavior: string, issues: string }
        record ended { reason: u32, descriptor: u32, aux0: u64, aux1: u64, said: option<string>, invalid-answer: option<invalid-answer> }
        call: func(arguments: string) -> result<string, ended>;
      }
    }

Everything inside such an interface is the boundary's: the function's name and the records of a
call that ended. The names a model gives are the package's and the interface's, so a behavior may
be called `ended` or `call`, and `shop.order` declaring `admit`
(`souther:program-shop-order/admit@0.1.0`) is not `shop` declaring `orderAdmit`
(`souther:program-shop/order-admit@0.1.0`). The typed interfaces below are laid out the same way.

The interfaces are at a version of their own, `0.1.0`: the version of how a call crosses as JSON
and of where its interface is, and not of the model, whose behaviors are its own. It moves when
either changes, so what was written against one version is handed no interface of another by the
same name.

The string is the envelope the core export answers with. What the component adds is who owns the
memory it crosses in: the host lowers the argument through `cabi_realloc` and reads the answer out
of an area in this memory, and the post-return says when the whole of it goes back. That is the
bracket a core caller keeps, moved to where the format states it.

A call the runtime ended answers `err`, with the whole of a core module's abort record: the
reason — 3 for arguments that are not JSON, 6 for a division by zero, and the rest as `RuntimeAbi`
numbers them — the descriptor of the type it is about, and the two words the reason carries. For
9, `said` is what the model wrote where it said a position gets no value. For 13,
`invalid-answer` names the behavior whose import answered wrongly and carries the issues the
record points at. For every other reason each is `none`. A core module traps there and its host reads the record afterwards, which a component cannot
offer, because an instance that has trapped cannot be asked anything again. So when the core module
is linked for a component, the one runtime function every ended call leaves through is replaced by
a throw that carries nothing, and each lifted function catches it and answers what the record
holds. The outcome is written to a static area rather than the arena, so a call that ended because
memory ran out is answered too. The instance answers the next call as it would have. A trap the
runtime gave no reason for is not an exception, and no catch stops it, so it stays a trap.

An argument too large for memory is the one failure that is not answered as `err`. The host lowers
it through `cabi_realloc` before the lifted function runs, and the component model lets a realloc
answer a place or fail the call, nothing else. So that call never begins, and the host is told it
failed as it would be of a trap.

A type a module publishes is offered too, to be read on its own as the core module's
`__souther_decode` reads it: an interface per type, whose one function is `decode`, under a
package of its own.

    world root {
      export souther:program-cart/line-item@0.1.0;
      export souther:decode-cart/sku@0.1.0;
      export souther:decode-cart/line-item@0.1.0;
    }
    package souther:decode-cart@0.1.0 {
      interface sku {
        record invalid-answer { behavior: string, issues: string }
        record ended { reason: u32, descriptor: u32, aux0: u64, aux1: u64, said: option<string>, invalid-answer: option<invalid-answer> }
        decode: func(value: string) -> result<string, ended>;
      }
      interface line-item {
        // the same
      }
    }

It takes one value of the type as JSON and answers `{"value": ...}` or `{"issues": [...]}`, or
ends as a behavior does. The types are in a package apart from the behaviors', because a type and
a behavior may come to one interface name (`LineItem` and `line_item`).

A name is not the same string on both sides — Souther writes one convention and an interface
another — so where two behaviors of a module, or two types, would come to one interface name
(`withVat` and `with_vat`), this refuses rather than exporting one of them twice, and so it does
two modules whose packages would have one name (`shared.money` and `shared_money`).

A behavior the program does not implement is asked for, under a package of its own, and offered
as well where its module publishes it, since a call through the offer is read as the behavior's
types before anything is asked of what answers it:

    world root {
      import souther:reached-rates/today@0.1.0;
      export souther:program-rates/today@0.1.0;
      export souther:program-rates/priced@0.1.0;
    }

One interface says what the program answers and the other what it has to be given, so a name says
which of the two it is. What stands between them is two small core modules. A program reaches out
through a call in its own memory — a behavior's number and where the arguments are, answered with
where the answer is — and a component's call carries a string and answers one, so something has to
change one into the other, and what it needs is the program's memory. That memory does not exist until the
program has been instantiated, which cannot happen until something answers what it reaches out for.
So the first module is instantiated before the program and answers by calling through a table it
exports, which is empty; the program is instantiated against it; the component's own calls are
lowered against the memory that now exists; and the second module, instantiated last, writes those
lowerings into the table as it starts. The table is full before anything outside has been handed
anything that could reach a call through it.

The tests read the component back out of what was written, which says the sections hold what they
were meant to hold and nothing about whether an index in one section names the thing in another —
and a component that reaches out is almost entirely indices between sections. That is the format's
question, so the build asks the format: CI validates a component this writes, and one that reaches
out, with `wasm-tools`.

Validating says each index names something of the right type, and not that a function lifts the
right one: every function takes a string and answers the same result, so a lift naming another
behavior's core function, or another type's reading, is still valid. So CI also calls each
function of one component with `wasmtime` and compares what it answers, and calls one that
reaches out, composed with a component written in the text format that answers it. The JVM tests
run no component.
The runtime functions a component's canonical calls go through are asked directly instead,
which is where the one question the writing cannot answer — where a result may begin — can be put.
The two modules a program reaches out through are run the same way, against lowerings that write
what a lowering writes, because what could be got wrong about them is which behavior a numbered
call reaches, what it answers of where the lowering put the answer, and that it calls the lowering
once.

## As a typed component

`--component --component-abi typed` writes a component whose functions take and answer the model's
types, so that a caller generating bindings from the component (`jco types`, `wit-bindgen`,
wasmtime's `bindgen!`) gets `DraftRequest` rather than a string, and `wac` checks what it composes
by type. The interfaces are a version of their own, `0.3.0`, which is how a Souther value crosses
typed and not any model's types.

    world root {
      import souther:typed-types/trip@0.3.0;
      export souther:typed-program-trip/submit@0.3.0;
      export souther:typed-decode-trip/draft-request@0.3.0;
    }
    package souther:typed-types@0.3.0 {
      interface trip {
        type t-employee-id = string;
        record t-draft-request { applicant: t-employee-id, planned-cost: s64 }
        record t-rejected { reason: string }
        record t-submitted { applicant: t-employee-id, planned-cost: s64 }
        variant b-submit-result { rejected(t-rejected), submitted(t-submitted) }
      }
    }
    package souther:typed-program-trip@0.3.0 {
      interface submit {
        use souther:typed-types/trip@0.3.0.{t-draft-request as m1-trip-t-draft-request, b-submit-result as m1-trip-b-submit-result};
        record issue { path: string, code: string, message-key: string, meta: string, message: option<string> }
        record invalid-answer { behavior: string, issues: list<issue> }
        record ended { reason: u32, descriptor: u32, aux0: u64, aux1: u64, said: option<string>, invalid-answer: option<invalid-answer> }
        variant refusal { issues(list<issue>), ended(ended) }
        call: func(request: m1-trip-t-draft-request) -> result<m1-trip-b-submit-result, refusal>;
      }
    }
    package souther:typed-decode-trip@0.3.0 {
      interface draft-request {
        use souther:typed-types/trip@0.3.0.{t-draft-request as m1-trip-t-draft-request};
        // issue, invalid-answer, ended and refusal, as above
        decode: func(value: m1-trip-t-draft-request) -> result<m1-trip-t-draft-request, refusal>;
      }
    }

A behavior is an interface of its own, called what the model calls the behavior, in a package of
its module: `souther:typed-program-trip/submit`. Its one function is `call`, whatever the behavior
is. A type a caller reads on its own is an interface the same way, under `souther:typed-decode-*`,
and its one function is `decode`; what the program reaches out for is under
`souther:typed-reached-*`, and is `call` too. The module is in the package's name and the behavior
is the interface's, so where the one ends is where the `/` is: `shop.order` declaring `admit` is
`souther:typed-program-shop-order/admit`, and `shop` declaring `orderAdmit` is
`souther:typed-program-shop/order-admit`.

Nothing the boundary calls its own is a name a model can take. A model's behavior may be called
`call`, and its types `Refusal` or `Issue`: an interface of functions declares none of the model's
types and uses each under the type's module and name, `m1-trip-t-draft-request`. The number is how
many words the module's name is, so `sales.orderLine` (`m1-sales-t-order-line`) is not
`sales.order.Line` (`m2-sales-order-t-line`), and the name is the same in every interface that uses
the type, whatever else that interface uses.

A module's types are an interface of their own, which the component imports and which declares
each type once. Every interface naming one uses it from there: what the program offers, what a
caller reads on its own, and what the program reaches out for. Importing it asks nothing of a host,
since it holds only types, and two components built to it compose by those names.

A types interface holds three kinds of name, and each kind starts as no other does: a type the
model declares is `t-` and its name (`t-draft-request`), the union a behavior answers that nobody
named is `b-`, the behavior and `-result` (`b-submit-result`), and a type of another module it uses
is `m`, a number and the rest, as in an interface of functions. WIT has no name a Souther name
cannot come to, so the model's own types are marked as the made ones are: a model may declare
`SubmitResult` beside a behavior `submit`, or `M1SalesOrder` beside a use of `sales.Order`, and
each is the type it is. A case of a variant and a field of a record are called what the model calls
them, since nothing else is named where they are.

A product is a `record`, a newtype a `type` naming what it wraps, a sum a `variant` whose cases are
named after their types (an `enum` where none carries anything), and a union a behavior answers
that nobody named is `b-<behavior>-result`. A unit standing as a value is an `enum` of itself alone.
A list and a set are a `list`, an optional field an `option`, and a map a `list` of `tuple`s of a
key and a value: a WIT `map` takes no enumeration as its key, and is not yet where every runtime is.
An `Int` is an `s64`. A `Decimal` and the four temporals are a `string`, the text the JSON
boundary writes them as, since WIT has no exact decimal and no local date. A type that holds itself
is refused where it would cross, because WIT declares no recursive type; one that no boundary names
is not.

Two things a Souther type says WIT does not. A newtype is a `type` naming what it wraps, and a WIT
`type` is another name for the same type rather than a type of its own: `employee-id` and
`product-id` over `string` are one type to WIT and to `wac`, and a caller handing one where the
other goes is told nothing by either. Souther holds each to its own rules when it reads it, and
does not know which of the two the caller meant where both rules hold. And an interface is named
after its module, `souther:typed-types/customer@0.3.0`, which says nothing of which program the
module is from: two programs built apart that each declare a `customer` module with types of its
own offer interfaces of one name that are not one interface. What the typed interfaces are for is
composing components built from one model; naming a model in them is a question of its own, and
not one the version answers, which is how a value crosses and not whose it is.

WIT says the shape of a value and nothing of its rules. What a typed function is handed is made
into the document the JSON boundary would have parsed and read by the same readers, so a newtype's
rules, a set's distinct members and the text of an amount or a date are held to as they are there,
and an issue names the same place, `/0/applicant`. The one thing only a typed caller can get
wrong is the text of an amount, which it hands over as a string: text that is no amount is refused
as `invalid_format` at its place, as text that is no date is, rather than as a string standing
where a number goes. What goes back out is written straight into the
Canonical ABI's layout, a set's members and a map's entries in the order JSON writes them. A call
the boundary refused answers `err(issues(...))`, and one the runtime ended `err(ended(...))` with
the whole of a core module's abort record, as the JSON component's `ended` carries it; a function the program reaches out to that answers
a value breaking its type's rules ends the call with reason 13, its issues as records. An issue's
`meta` stays JSON text, since what it holds depends on its `code`.

Where each value lies in memory and what core values it flattens to is worked out once, in
`CanonicalAbi`, and carried to the runtime beside each type's descriptor; the runtime works out
nothing itself. CI holds the flattening of every function of the typed interfaces of a program
writing every form to what `wasm-tools component embed --dummy` says of the same WIT, and calls a
typed component, and one composed with what answers what it reaches out for, with `wasmtime`.

## What is not written yet

- A behavior whose body nobody has written yet: one that says what it depends on and has no `let`.
  The language takes it as a model on its way to being written, and this backend has nothing to
  write for it, so the program is refused.
- A list or a map that holds functions, as `[ x -> x + 1, x -> x * 2 ]` does, whether it holds them
  as they are or inside an optional, a tuple or another list. The program is refused, naming the
  function's type. A function bound to a name, handed over, answered, or held in an optional or a
  tuple that no list or map holds is written.

## Running it

    souther compile --target wasm src/ -o program.wasm
    souther compile --target wasm src/ -o program.wasm --component
    souther compile --target wasm src/ -o program.wasm --wit program.wit
    souther compile --target wasm src/ -o program.wasm --component --component-abi typed

Everything after `wasm` is this backend's: the `souther` command line reads none of it, finds the
backend's jar, loads it beside its own compiler and runs it in its own JVM. So the jar holds this
backend's classes and no compiler: the Souther that reads the program is the command line's. It
finds the jar in `$SOUTHER_HOME/backends`, or where
a package manager installed it, by `META-INF/souther/backend.properties`, which names the target,
`wasm`, and the Souther the jar was built against. Only a jar built against the Souther that runs it
is chosen; under another, `souther compile --target wasm` is refused before anything is compiled.

The jar `mvn package` writes is a backend like any other, and a clone installs it by putting it in
a `$SOUTHER_HOME/backends` of its own. The CLI looks there only while `SOUTHER_HOME` is set, and
before it looks where a package manager installed one, so the build stands in for an installed
backend in the shell that exports it and nowhere else:

    mvn package
    export SOUTHER_HOME="$PWD/.souther-home"
    mkdir -p "$SOUTHER_HOME/backends"
    ln -sf "$PWD"/target/souther-wasm-compiler-*-cli.jar "$SOUTHER_HOME/backends/"

A link rather than a copy, so the CLI runs what the last `mvn package` wrote, and a jar since
cleaned away is refused as a link to nothing rather than an older build run in its place.

The jar is no program of its own, and `java -jar` does not start it: the command line is what runs
it, and what checks which Souther it was built against.

`--wit` writes what the program offers and what it has to be given, as a reader of interfaces reads
them. The same either way: a component carries it and a core module does not, but what a program
offers is the program's. With `--component-abi typed` it writes the typed interfaces, and the
same whether a component is written or not; `--component-abi` on a line asking for neither a
component nor its interfaces is refused. Every name a module or a behavior gave is written escaped, `%doubled`,
since a model may call one what WIT has a word for (`record`, `func`) and which words WIT has is
WIT's to add to; a reader of interfaces reads an escaped name as the name.

A directory is read for the `.sou` files under it, in the order their paths sort, so one command
line is one program every time. Sources are read as `souther compile` reads them: a link under a
named directory is refused rather than followed, a directory under it that cannot be read is
refused rather than left out, and a lone file with no `module` header is the module its file names.
Nothing is written where the module would go unless the whole program compiled: what stopped goes to the error stream, and it says which kind of stop it was —
a program the language refuses answers differently from one this backend does not write yet, and
both differently from a command line that named no compile.

## What a call costs

Reading, sorting and settling grow with what they were given and not with the square of it. That
is asked of the build rather than written down here, because a number written down here would be
this machine's on the day it was measured: `WhatACallCostsGrowsWithWhatItWasGivenTest` hands each
of them four times as much and requires it to cost well under sixteen times as much.

A loose bound on purpose. It does not say a call is fast — it says that reading an object, sorting
a list and settling a set have not gone back to asking every part about every other part, which
three of them were doing while every other test passed. A test that hands over three of something
cannot tell the two shapes apart.

Changing a collection one member at a time is held to a bound of its own, however the body holds
it, and on the room a call takes rather than its time: what copying costs is room, and room is
counted the same on every run and every machine. `ATreeStaysOrderedAndBalancedTest` walks the trees
a set and a map are held as, node by node, and holds each to its order, its sizes and its balance.
A list, a set and a map changed are new ones and the one each was made from stays what it was, as on
the JVM, whose collections are persistent. Here a list joined on writes into its own array where
nothing was made from it yet, and a set or a map put into or taken out of is a tree that shares all
but a path with the one before (`runtime/src/tree.rs`). Copying instead, `List.drop`,
`List.distinct`, `List.partition` and a set grown in a fold took the square of their length, and
`List.drop` over sixty-four thousand elements ran out of memory.

## Calling one from JavaScript

A core module is what a browser reads, so a program compiled here is loaded with
`WebAssembly.instantiateStreaming` and called with no toolchain in between.
[`examples/react-cart`](examples/react-cart) is a domain model priced from a React form: the rules
are in the Souther source and nowhere else, and where the boundary will not read what it was given
it says which part it will not read, as a path into the arguments. It also shows the two things a
caller outside the JVM has to get right: an amount crosses as its digits rather than through a
JavaScript number, and a behavior the model reaches out for is supplied by name, from the list the
module carries.

## What it has been run against

The projects in [souther-lang/examples](https://github.com/souther-lang/examples) are the programs
this is meant to compile, and they are not written against it. Every defect the tests here had no
fixture for came from running them.

The build does not run them. They follow the compiler's own releases, so a build that compiled
whatever they held would fail whenever the two were a release apart, for a reason that is in neither
this repository's change nor the compiler's. Compile them by hand where that is the question:

```sh
souther compile --target wasm <project>/src/main/souther -o /tmp/<project>.wasm
```

`invoicing` is written against a module `sharedmoney` publishes, so it takes both directories.

## Building

    mvn test

The compiler this reads a program through is a published artifact, so a build resolves it the way
it resolves anything else and there is nothing to install first.

## Releasing

The `souther` CLI fetches the backend from Maven Central where none is installed, and trusts it
because a released file there cannot change. It reads `souther.version` out of each release's pom
and takes the newest release built against itself, so each Souther release needs a release of this
backend built against it.

So the backend is released at the version of the Souther it is built against: 0.4.1 is built
against Souther 0.4.1, and `@souther-lang/wasm` is published at the same number. A number of its
own would say nothing the Souther's does not. A fix here between two Souther releases is released
as `<souther>-<n>`, `0.4.1-1` after `0.4.1`, which the CLI takes as the newer of the two built
against Souther 0.4.1. npm reads a version with a dash as a prerelease, older than the one before
the dash, so `@souther-lang/wasm` is not published at such a number, and a fix that changes it
waits for the next Souther.

A release is built against a released Souther and nothing else: `souther.version` in `pom.xml`
names one on Maven Central, and `@souther-lang/wasm` asks for a released `@raoh/core`. The jar's
manifest records the backend's version as `Implementation-Version`.

Nothing is published from CI. A release sets the version and `souther.version` on `main`, tags the
commit `v<version>`, and from a clean clone at that tag runs

    mvn -Prelease deploy
    (cd packages/wasm && npm publish)

The `release` profile refuses a snapshot version or dependency, a tree with changes HEAD does not
record, and a HEAD not tagged for the version, and cleans before it builds.

## Licence

Eclipse Public License 2.0, except for `src/main/java/souther/wasm/emit`, which is a copy of
[rontolisp](https://github.com/making/rontolisp)'s wasm assembler under the Apache License 2.0 —
the package name was rewritten and nothing else, which each file says at its head. `NOTICE` has the
attribution, and also lists what the runnable jar carries inside it, since distributing that jar
distributes those too.
