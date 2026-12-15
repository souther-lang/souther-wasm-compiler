// What the conformance fixtures are compared by, held to the cases that tell its contract from the
// ones it could be mistaken for: a number and text, a number's scale, and an object's order.

import assert from "node:assert/strict";
import { describe, it } from "node:test";
import { parse } from "@raoh/core";
import { sameJson } from "./same-json.ts";

describe("two JSON values", () => {
  it("are the same where they are one value written, and not otherwise", () => {
    const same: [string, string][] = [
      ["1", "1"], ["1", "1E0"], ["1.5", "15e-1"], ["-0.5", "-0.5"], ['"1"', '"1"'], ["null", "null"], ["true", "true"],
      ["[1,2]", "[1,2]"], ['{"a":1,"b":[2]}', '{"b":[2],"a":1}'], ["{}", "{}"], ["[]", "[]"],
    ];
    const different: [string, string][] = [
      ["1", '"1"'], ["null", '"null"'], ["true", '"true"'], ["1", "1.0"], ["1.50", "1.5"], ["1", "2"], ["0", "null"],
      ["[1,2]", "[2,1]"], ["[1]", "[1,1]"], ['{"a":1}', '{"a":1,"b":2}'], ['{"a":1}', '{"b":1}'], ["{}", "[]"],
      ["false", "null"], ['""', "null"],
    ];
    for (const [left, right] of same) {
      assert.ok(sameJson(parse(left), parse(right)), `${left} is ${right}`);
      assert.ok(sameJson(parse(right), parse(left)), `${right} is ${left}`);
    }
    for (const [left, right] of different) {
      assert.ok(!sameJson(parse(left), parse(right)), `${left} is not ${right}`);
      assert.ok(!sameJson(parse(right), parse(left)), `${right} is not ${left}`);
    }
  });
});
