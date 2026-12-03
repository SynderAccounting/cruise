#!/usr/bin/env node
import { buildProgram } from "./cli.js";
import { failure } from "./errors.js";

// `cruise --json … | head` closes the pipe early; without this, Node prints an EPIPE stack trace on exit.
process.stdout.on("error", (error: NodeJS.ErrnoException) => {
  if (error.code === "EPIPE") process.exit(0);
  throw error;
});

try {
  await buildProgram().parseAsync(process.argv);
} catch (error) {
  const { message, exitCode } = failure(error);
  process.stderr.write(`${message}\n`);
  process.exitCode = exitCode;
}
