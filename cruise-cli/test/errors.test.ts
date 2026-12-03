import { describe, expect, it } from "vitest";
import { CliError, failure } from "../src/errors.js";

describe("failure", () => {
  it("is a command's error message without the escape sequences the portal's text may carry, and its exit code", () => {
    expect(failure(new CliError("400 \u001b]0;pwned\u0007Unknown key\r", 2))).toEqual({ message: "400 Unknown key", exitCode: 2 });
  });

  it("is any other error's stack, without escape sequences, and exit code 1", () => {
    const error = new TypeError("bad \u001b[2Jvalue");
    error.stack = "TypeError: bad \u001b[2Jvalue\n    at parse (cli.js:1:1)";

    expect(failure(error)).toEqual({ message: "TypeError: bad value\n    at parse (cli.js:1:1)", exitCode: 1 });
  });
});
