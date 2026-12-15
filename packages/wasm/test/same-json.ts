// Whether two JSON values, as Raoh's `parse` reads them, are one value written: what a fixture says
// a backend answers is held to what it answers by this, and nothing else.

import { Decimal, JsonNumber } from "@raoh/core";

/**
 * Whether `left` and `right`, each a JSON value as Raoh's `parse` reads one, are the same value
 * as Souther writes values: of one kind, a number never text and nothing never `"null"`; two
 * numbers the same where they are one amount at one scale, so `1` is `1E0` and is not `1.0`, since
 * the scale is part of what an encoder writes; arrays the same members in the same order; objects
 * the same members, whatever order they are written in.
 */
export function sameJson(left: unknown, right: unknown): boolean {
  if (left instanceof JsonNumber || right instanceof JsonNumber) {
    return left instanceof JsonNumber && right instanceof JsonNumber
      && Decimal.parse(left.lexeme)!.equals(Decimal.parse(right.lexeme));
  }
  if (Array.isArray(left) || Array.isArray(right)) {
    return Array.isArray(left) && Array.isArray(right) && left.length === right.length
      && left.every((each, at) => sameJson(each, right[at]));
  }
  if (left instanceof Map || right instanceof Map) {
    return left instanceof Map && right instanceof Map && left.size === right.size
      && [...left].every(([name, each]) => right.has(name) && sameJson(each, right.get(name)));
  }
  return left === right;
}
