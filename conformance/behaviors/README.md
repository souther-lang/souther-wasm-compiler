# What a call answers, held for every backend

Each file here is a model and its cases. A case says which behavior is called with which arguments,
what a host answers for each behavior the model leaves to one, and what comes back: `value`, or
`abort` naming the reason Souther gives (`AbortKind`). Every backend is made to answer every case,
and neither is the other's oracle (`EveryBackendAnswersACallAsTheFixtureSaysTest`): the wasm module
through each way a call crosses into it, and the JVM through the classes it writes, built as a
Java caller builds them with a Java class standing in for each host.

A case calls a behavior Souther implements, with a body or written as stages. A call straight to a
behavior a host implements is no case here: on the JVM it is Java calling Java, which crosses into
nothing generated, so no answer is every backend's.

## What a case may state today

A runner reads only what some case needs, and refuses anything else by name rather than reading it
some way of its own. A case that steps outside this fails on the runner that cannot read it yet,
with a message saying what it could not read; that is the runner to extend, not the backend to
suspect.

| Where it stands | Read |
| --- | --- |
| An argument | `Int`, or a declared type through its own codec |
| What a behavior answers | `Int`, a declared type, or an anonymous union of products |
| What a host answers | `Int`, a declared type, or an anonymous union whose case is a product its own module declares |
| How a call ended | any `AbortKind` |

Not read yet, on the JVM: any other scalar, a collection taken or answered as such, a union
written as an enumeration, and a host's answer of a union case that is wrapped or reached through a
bridge. A case is every backend's, so what the narrowest runner reads is what a case may state.

What a call ended for is what each backend said it ended for: the module's failure record, and the
reason the JVM's runtime threw its exception for. A model may hold as many ways to end as it likes,
and none is worked out from the model.

A host answers the same value however it is called. A behavior of no inputs cannot say what its
answer keeps (E1617), so its rule is stated by the behavior that calls it.
