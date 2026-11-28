import { readFile } from "node:fs/promises";
import type { Readable } from "node:stream";
import type { Command } from "commander";
import { CliError } from "../errors.js";

export type FeedbackFlags = { message?: string; file?: string };

/** `-m` and `-F`, described as `what` the text is to the command. */
export function addFeedbackFlags(command: Command, what: string): Command {
  return command
    .option("-m, --message <text>", what)
    .option("-F, --file <path>", `${what}, read from a file ('-' reads stdin)`);
}

/** The text of `-m` or `-F`, trimmed; undefined when there is none. Both at once is refused, and so is a file that cannot be read. */
export async function readFeedback(flags: FeedbackFlags, stdin: Readable = process.stdin): Promise<string | undefined> {
  if (flags.message !== undefined && flags.file !== undefined) throw new CliError("Use -m or -F, not both.");
  let raw = flags.message;
  if (flags.file === "-") raw = await readAll(stdin);
  else if (flags.file !== undefined) raw = await readText(flags.file);
  const text = raw?.trim();
  return text ? text : undefined;
}

/** All of a stream, decoded once, so a character split between two chunks survives. */
async function readAll(stream: Readable): Promise<string> {
  const chunks: Buffer[] = [];
  for await (const chunk of stream) chunks.push(typeof chunk === "string" ? Buffer.from(chunk) : (chunk as Buffer));
  return Buffer.concat(chunks).toString("utf8");
}

async function readText(path: string): Promise<string> {
  try {
    return await readFile(path, "utf8");
  } catch (error) {
    const reason = (error as NodeJS.ErrnoException).code ?? (error as Error).message;
    throw new CliError(`Cannot read ${path}: ${reason}.`);
  }
}
