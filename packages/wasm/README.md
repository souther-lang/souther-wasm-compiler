# @souther-lang/wasm

Loads a Souther program compiled to WebAssembly by `souther compile --target wasm`, calls it, and
writes the TypeScript binding of what it offers.

## A binding is read off the module

A compiled module says what it offers in `souther:surface`: its behaviors, what each takes and
answers, what it reaches out for, and what a value of each type looks like. The binding is written
from that and nothing else, so a project compiles the module and then writes the binding from it:

    souther compile --target wasm src/main/souther -o cart.wasm
    souther-wasm-bindings cart.wasm -o src/cart.ts

```ts
import { load } from "./cart.ts";

const cart = await load("/cart.wasm");
const answer = cart.modules.cart.price({ lines, member: "Premium" });
if (answer.issues === undefined && answer.value.type === "Priced") {
  show(answer.value.total);
}
```

What the model names stays under the name it gives: a behavior is `bound.modules.<module>.<behavior>`,
a type a value can be read as on its own is the decoder `bound.decode.<module>.<Type>`, and the
decoder of the same type as a form gives it `bound.form.<module>.<Type>`. Only behaviors the module
publishes are there to call. What the host supplies is every behavior the program reaches
out for, published or kept, by `"<module>.<behavior>"`. Each declaration is a type called by its
module and its name, with `$` where the model writes `.` and between the two: `shop.Line` is
`shop$Line`, and `shop.order.Line` is `shop$order$Line`. A page that wants a shorter name writes
`import { type shop$Line as Line }`. No model writes `$` in a name, so a type of the model's is
never what the binding declares itself (`Bound`, `Supplied`, `load`, `CONTRACT`) nor what
TypeScript reserves, and what a type is called does not change with what else the model declares.

A name is written as the model wrote it, in whatever script, where TypeScript reads it as an
identifier, so a model written in Japanese has a binding written in Japanese. Any other name is
written under a `_` of its own, with a `_` in it doubled and a character TypeScript does not read
there written as its code point: `p.a࢏` is `_p$a_u088f_`, and `p.a_u088f_`, which is written as it
is, is `p$a_u088f_`, another name. A parameter is called what the model calls it, with a `$` after a
name TypeScript reserves (`new$`), and `$0`, `$1`… by its place where the model gave none.

So a case or a field renamed in the model is a type renamed in the binding, and a page still
reading the old one stops compiling. A product is an object type, a newtype the type it is written
as, a sum the union of its cases discriminated by `type`, an enumeration the union of its names, an
`Int` a `bigint` and a `Decimal` raoh-ts's `Decimal`, as Raoh's `long()` and `decimal()` give them,
and a temporal its text. A record holds every field its type declares, both ways, and an optional
field with nothing in it holds `null`: TypeScript reads a field an object leaves out as the member
every object has under that name, so a field called `constructor` or `valueOf` could not be left
out as any other could, and no field is. What a decoder or a form reads is not typed, and there a
field left out is nothing, as the module reads it. A `Map` is a `ReadonlyMap` both ways, keyed by
what the model keys it by, so `get` answers `undefined` for a key it does not hold, whatever the key
is (`constructor`, `__proto__`), and the type says so.

What a page hands over is one of two things, and which decides what is done to it. A value of the
binding's types — an argument of a behavior the binding calls, or the answer of a function supplied
through it — meets its type, and is written by it, as TypeScript reads a value of it: a record is
the fields its type declares, each what reading it answers, a getter's included, and a map is what
iterating it gives, whatever class implements `ReadonlyMap`. So no value that meets a type is
written as some other value on its way to the module. A value nothing typed — what a decoder or a
form reads, an argument of `program.call`, the answer of a function supplied to `load` without a
binding — is the model's to judge, and is handed over as Raoh reads it: every member it holds, an
array as an array and an object as an object, wherever in the value it stands. A form's text where
a number or a yes or no is read as what it spells is the one thing done to it. A module never
answers a value that is not of its type, and where one did, the call ends rather than answering it:
a required field it left out is not read as nothing.

What crosses is read as the surface says each value is, so no count or price is rounded however
many digits it has: a `bigint` and a `Decimal` are handed over as the numbers they are and come back
as the same types, and what came back is handed over again as it is. A string is never a number
here, so a page handing one where the model takes an `Int` does not compile; `Decimal.parse("1.10")`
and `Decimal.of(3)` make a `Decimal` to hand over, and `decimal.toString()` writes its digits.

## A form hands over what was typed

Every box of a form holds text. `bound.form.<module>.<Type>` reads a value as a form gives it: text
that spells a JSON number where the type has an `Int` or a `Decimal` is that number, and `"true"`
and `"false"` where it has a `Bool` are those. What the text spells decides it, and nothing else:
any other text is handed over as it was typed, and the model says what is wrong with it, at its
path, as it says of anything else. Nothing is trimmed, and nothing about what a quantity is or what
a code looks like is decided in the page.

What an empty box means is not something its text says. An optional `String` holds the empty string
as well as nothing, so an empty box is the empty string unless the page says otherwise:
`bound.form.<module>.<Type>.emptyAsNothing()` reads an empty box as nothing wherever the type has an
optional value. An empty box where a value is required is handed over as it is, either way.

```ts
const read = cart.form.cart.Cart.decode({ lines: [{ sku: "ABC-1234", quantity: "two", unitPrice: "1500.00" }], member });
read.issues?.at(["lines", 0, "quantity"]).map((issue) => messageOf(issue, locale)); // ["expected long"]
```

A binding knows what it was generated from, and says it as `CONTRACT`: `surface`, the SHA-256 of
that module's `souther:surface` section as its bytes are, and `representation`, the number of how
this package represents values (`REPRESENTATION` in `src/values.ts`). The two are checked apart and
a refusal says which failed. Loading any other module through the binding is refused, rather than
calling it with the first one's numbers and shapes; so is loading it through a package that
represents values another way, which would hand the page values its types do not describe, and
the refusal says whether the package is earlier or later than the binding. Generate the binding
again whenever the module is compiled again or this package is upgraded to another representation.
A binding generated before `CONTRACT` says one fingerprint of the two together, and is loaded only
where that is the fingerprint of the module's surface under this package's representation.

## What is checked when a module is loaded

Each of these is a different question, and a module failing any of them is refused when it is
loaded, not when it is first called:

- the runtime's ABI, which says how a call into the module is made and how it ends, read from the
  module's `souther:abi` section: four bytes, little-endian. A module with none was compiled by a
  compiler older than this package, and is to be compiled again;
- the surface: its `version`, which says how what the module says is to be read, then every member
  as a compiler writes it, each type the kind a compiler writes where it stands — an optional only
  in a field or what a newtype wraps, and never of an optional; a union only in what a behavior
  answers; a map keyed only by text, a temporal, an enumeration or a newtype over one of those —
  and then what its members say of each other — one module, behavior, declaration or field of each
  name, every type it names declared, no newtype that comes back to itself, the numbers it gives
  each given once from nought, a sum's cases told apart in the form they travel in, and a union's
  cases the ones its members descend to. What a surface says that no compiler writes is refused
  here, so nothing that reads it afterwards asks again;
- the binding's contract, which says the module is the one the binding was written from, and this
  package represents values as the binding was written for;
- what the module imports, which has to be the one function this glue hands it;
- what the module exports, which has to hold everything this glue calls: what the runtime gives
  every module, and each behavior the surface says is exported;
- what is supplied, which has to be a function for every behavior the program reaches out for;
- and, once it is instantiated, that the runtime answers the ABI its section says.

A refusal names every part it is about: each behavior nothing answers, each import, each export.
All but the last are checked before the module is instantiated, since instantiating it runs it.

What a module writes after it is loaded is read as strictly: an answer is an object holding its
`value` or its `issues` and nothing else, a value holds what its type has and nothing else, and a
failure record names a reason the runtime gives, with each address in a wasm32 memory. A value is
read in the one form Souther's encoder writes it in, which is narrower than what a boundary reads:
an amount with as few digits as carry it (`1.5`, never `1.50`), an `Int` never `-0`, text in NFC,
a `Time` or a `DateTime` to the second and with its seconds only where there are some, an
`Instant` in UTC with a fraction of three, six or nine digits only where there is one, and a set's
members each once, in ascending order of what each is written as. So no value a page is handed is
one it could hold two ways. A module
that writes anything else has broken the protocol this package speaks with it, and the call throws
a `ProtocolViolation` saying what was written, rather than a value or issues a caller would have to
doubt. A failure record that is there but cannot be read is an `UnreadableEnding`, which keeps the
record and the trap.

What answers each behavior is taken when the module is loaded, and called as a function, with
`this` undefined: a function put under the name afterwards is not the one the program calls, so a
page that means to change what answers one supplies a function that asks something it can change.

`load` is the only way a program is made, so the package exports `Program` as a type and not as
something to construct.

## What the boundary would not read

A behavior's answer and a value read on its own are each a `Reading<T>`, which is
[raoh-ts](https://github.com/raoh-project/raoh-ts)'s `Result<T>`: the value, or the `Issues` the
boundary found. Each is a raoh-ts `Issue` — a `Path`, a `code`, a `messageKey`, `meta`, and the
sentence the decoder gave where it said one in its own words — read from what the module wrote as
Raoh reads JSON, so a bound in its metadata is the amount it was: a `bigint` where it is written as
an integer, a `Decimal` at its scale where it is not. `messageOf(issue, locale)` writes the sentence
a person reads from Raoh's catalogue, and `messagesFor(locale)` is the catalogue itself, saying of
Souther's own issues (`invariant_violation`) what the JVM says. So a form says what the JVM would
have said, in English or Japanese, and the rule it is about is written in the model and nowhere
else.

`issues.at(path)` gives the issues at one path, which is what a form shows beside the field it names.

A call that ended without a value throws an `Ended`. It carries the whole record the module wrote,
as a JVM host reads it: the `reason`, the `descriptor` of the type it is about, and the two words
`aux0` and `aux1`. Where the reason is a position the model said gets no value, `said` is what the
model wrote there. What the call ended with is what is thrown: the arena being given back after it,
or words the record points at that cannot be read, never take its place.

What a supplied function answers is read the same way, as the type its behavior declares, but
what is wrong with it is not the caller's to fix: the call throws an `InvalidSuppliedAnswer`, which
is an `Ended`, rather than answer issues. Its `behavior` is the name the function was supplied
under, and its `issues` say where in what the function answered each thing is wrong:

```ts
try {
  program.call("example.probe.readRows", []);
} catch (ended) {
  if (ended instanceof InvalidSuppliedAnswer) {
    ended.behavior; // "example.probe.readRows"
    ended.issues.list.map((issue) => `${issue.path} ${issue.code}`); // ["/1/id out_of_range"]
  }
}
```

A supplied answer of the right type is then held to what its behavior declares with `ensures`, as
an answer the model's own body gives is. One that does not keep it ends the call as an `Ended`
whose `reason` is 11, a behavior's answer not keeping what it promised, and the surface says which behaviors declare a rule and of
which case each is.

A type a value can be read as on its own is a raoh-ts `Decoder`. A value the model knows whole is
read by the model's own decoder; where a page reads something the model has no part in, such as a
box a person ticks to agree to terms, it reads it with Raoh, the model's types as its parts:

```ts
import { field, int, object } from "@raoh/core";

const order = object(field("sku", cart.decode.cart.Sku), field("count", int()));
order.decode({ sku: "nope", count: 1 }).issues?.list.map((issue) => issue.path.toString()); // ["/sku"]
```

The module reads the part, its rules included, and what it says is wrong is said at the part's
path. A member that is not there is read by the module as it reads one that is not there.

That takes the page and this package to use one `@raoh/core`: a `Path` the page's `field` hands
the model's decoder, and the `Issues` it hands back, are values of one copy of it. So this package
asks for `@raoh/core` as a peer dependency, which the project depends on itself:

    npm install @souther-lang/wasm @raoh/core@^0.9.2

Where a program comes to hold two copies anyway, a value of one met by the other is refused with an
error saying so, rather than read as something else.

What each value comes to, and what is read of it, is held for the JVM, the wasm module and this
package alike to the fixtures in the repository's `conformance/issues`.

## Where it runs

What is installed is JavaScript and its declarations, built from `src` into `dist`; Node runs no
TypeScript under `node_modules`. It needs Node 22 or later, or a browser with ES2024: what crosses is
read and written by raoh-ts, number by number as the surface says each is, and nothing of the
engine's own reading of a number is asked.

A binding is read by TypeScript 5.7 or later, with its declarations checked, which is what
`Uint8Array<ArrayBuffer>` in this package's own needs. The names it writes are those TypeScript's
scanner reads as identifiers, and that table is the same from 5.5 on and shorter before it. The
table the generator carries holds what 5.7 and the TypeScript the package is built with both read;
`npm run generate:identifiers` writes it again, and needs the network to fetch 5.7. The tests hold
it to the TypeScript installed, and CI compiles a binding under 5.7 itself
(`scripts/check-oldest-typescript.mjs`).

## Developing

    npm install
    npm run typecheck
    npm run build   # what a project installing this, and the example beside it, reads
    npm test        # needs the backend built (mvn package at the repository's root) and souther on the PATH

Developing it takes Node 22.18.0 or later, which runs the tests as the TypeScript they are written
in; `package.json` says that in `devEngines`, apart from the Node a project runs the package on in
`engines`.

The tests read `src` directly, except `test/installed.test.ts`, which packs the package as it would
be published, installs it into a project of its own, and writes, compiles and runs a page there. CI
also hands what it built there, the archives, the module and the compiled page, to that test run on
the oldest Node `engines` names, which installs and runs them with nothing of the repository's tools.

Raoh's catalogue is raoh-ts's, which ships the text of raoh-specification's. `@raoh/core` is asked
for as a peer in the range of its 0.9 releases from 0.9.2, which is the first to give `asArray` and
`asObject`, the readers a form's value is read by, and developed and tested against 0.9.2 exactly;
`test/installed.test.ts` installs it from what this directory installed, so the install reaches
nothing outside the machine.
