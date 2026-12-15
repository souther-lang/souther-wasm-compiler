// What this glue throws where a module wrote something the protocol between them has no place for.

/**
 * A module wrote what no module this glue reads writes: an answer that is neither a value nor
 * issues, a value that is not of its type, an issue missing a member, or a failure record whose
 * reason or words are none the runtime gives. The fault is the module's, or the build's that
 * paired it with this glue, and not the caller's: nothing a caller hands over makes a module write
 * one. What was written is not taken for anything else, so a call that met one has no answer.
 */
export class ProtocolViolation extends Error {
  constructor(message: string, options?: ErrorOptions) {
    super(message, options);
    this.name = "ProtocolViolation";
  }
}
