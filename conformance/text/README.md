# What a document handed over as text comes to

Each file here is a model and its cases. A case hands `inputText` over as it is, to be read as its
`type`, and says what comes back: `value`, the value as the backend writes it back; the issues, as
in `conformance/issues`; or `ended`, the call ended for text that is no JSON document, with the
fault its failure record names and `at`, the byte of the text the reading stopped at.

What is held here is the one question asked before any type is: which text is one JSON document.
Only a backend that reads the text itself answers it, so only one is held to these
(`EveryTextReaderSaysWhatTheBoundarySaysTest`): the wasm module, which reads a document with
`souther-json-syntax`. The JVM is handed a document its host has already read, and the TypeScript
glue a value of Raoh's input model, which it writes as JSON itself; what each reads is the value a
document comes to, which `conformance/issues` holds every backend to.

The module is handed its document by the glue that loaded it, which writes only JSON, so text that
is no document is a caller's mistake and not a value to judge: the call ends as `MALFORMED_JSON`
rather than answering issues.
