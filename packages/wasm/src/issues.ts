// What the boundary would not read, as Raoh's issues, and the sentence a person reads about it.
//
// An issue is Raoh's (spec §decoder-error): where it is, its code, the message key that says which
// of the code's constraints it was, and the metadata that constraint carries. The module writes
// each as JSON, and here it becomes a raoh-ts `Issue`, so a page handles it as it handles an issue
// of any decoder of its own, and its path can be extended where a module's type is read as part of
// a larger value. The sentence is written by Raoh's catalogue, against the message key, in the
// reader's language; Souther adds only the sentence for the issues of its own, which no catalogue
// of Raoh's has.

import { Decimal, Issue, Issues, JsonNumber, type MessageResolver, Messages, Path, type Result }
  from "@raoh/core";
import { ProtocolViolation } from "./protocol.ts";

/** What reading a value came to: the value, or the issues that kept it from being one. */
export type Reading<T> = Result<T>;

/**
 * The issues a module wrote, from its answer, `{"issues": [...]}`, as Raoh's `parse` reads it.
 *
 * Read as Raoh reads JSON, nothing in it is rounded: a metadata number written as an integer is a
 * `bigint`, one written with a fraction a `Decimal` at the scale it is written with, as the bound it
 * states was. A `message` an issue carries is what the decoder said in its own words, where it says
 * more than a template would — the form a temporal is written in — and stays the issue's sentence
 * in every language.
 */
export function issuesIn(answer: unknown): Issues {
  if (!(answer instanceof Map) || answer.size !== 1 || !answer.has("issues")) {
    throw new ProtocolViolation("the module wrote its issues as something other than an object holding them alone");
  }
  return issuesOf(answer.get("issues"));
}

/**
 * The issues a module wrote, as an array of them, which is never empty: each an object holding its
 * `path`, `code` and `messageKey` as text, and, where it has them, its `meta` as an object and its
 * `message` as text, and nothing else.
 *
 * @throws ProtocolViolation where they are not that, which no module writes
 */
export function issuesOf(written: unknown): Issues {
  if (!Array.isArray(written) || written.length === 0) {
    throw new ProtocolViolation("the module wrote issues that are not a list of at least one");
  }
  return new Issues(written.map(issueOf));
}

/** What an issue the module writes holds, and nothing else. */
const ISSUE_MEMBERS: readonly string[] = ["path", "code", "messageKey", "meta", "message"];

function issueOf(written: unknown): Issue {
  if (!(written instanceof Map)) {
    throw new ProtocolViolation("an issue the module wrote is not an object");
  }
  const unknown = [...written.keys()].filter((name) => !ISSUE_MEMBERS.includes(name as string));
  if (unknown.length > 0) {
    throw new ProtocolViolation(`an issue the module wrote holds ${unknown.map((name) => JSON.stringify(name)).join(", ")}, `
      + "which no issue does");
  }
  const text = (name: string): string => {
    const value = written.get(name);
    if (typeof value !== "string") {
      throw new ProtocolViolation(`an issue the module wrote has no ${name} written as text`);
    }
    return value;
  };
  const meta = written.get("meta");
  if (written.has("meta") && !(meta instanceof Map)) {
    throw new ProtocolViolation("an issue the module wrote has a meta that is not an object");
  }
  let path: Path;
  try {
    path = Path.parse(text("path"));
  } catch (cause) {
    throw new ProtocolViolation(`an issue the module wrote is at ${JSON.stringify(written.get("path"))}, which is `
      + "no path", { cause });
  }
  return new Issue(text("code"), {
    messageKey: text("messageKey"),
    path,
    meta: meta === undefined ? {} : metaOf(meta) as Record<string, unknown>,
    message: written.has("message") ? text("message") : undefined,
  });
}

/** A metadata value as the module wrote it, every number read as the amount it is written as. */
function metaOf(value: unknown): unknown {
  if (value instanceof JsonNumber) {
    if (/^-?[0-9]+$/.test(value.lexeme)) {
      return BigInt(value.lexeme);
    }
    const amount = Decimal.parse(value.lexeme);
    if (amount === undefined) {
      throw new ProtocolViolation(`an issue the module wrote has the number ${value.lexeme} in its meta, `
        + "which is no decimal");
    }
    return amount;
  }
  if (value instanceof Map) {
    return Object.fromEntries([...value].map(([name, each]) => [name, metaOf(each)]));
  }
  if (Array.isArray(value)) {
    return value.map(metaOf);
  }
  return value;
}

/**
 * The sentence for an issue of Souther's own, which no Raoh catalogue has a template for: a rule of
 * the model that is not a standard constraint, named by its module, type and clause, as the JVM
 * says it.
 */
function southerSentence(issue: Issue): string {
  if (issue.code === "invariant_violation") {
    const { module, type, clause } = issue.meta as { module?: string; type?: string; clause?: string };
    return clause === undefined
      ? `invariant violated on ${module}.${type}`
      : `invariant violated on ${module}.${type}: ${clause}`;
  }
  return `validation failed: ${issue.code}`;
}

const ENGLISH = Messages.english.withFallback(southerSentence);
const JAPANESE = Messages.japanese.withFallback(southerSentence);

/**
 * The catalogue a person reading `locale` is written to: Raoh's Japanese one for Japanese, its
 * English one for any other language, each saying of Souther's own issues what the JVM says.
 *
 * @param locale a language tag, `ja` or `ja-JP`
 */
export function messagesFor(locale = "en"): MessageResolver {
  return locale.split(/[-_]/)[0]?.toLowerCase() === "ja" ? JAPANESE : ENGLISH;
}

/** The sentence for `issue`, in `locale`, as {@link messagesFor} writes it. */
export function messageOf(issue: Issue, locale = "en"): string {
  return issue.message(messagesFor(locale));
}
