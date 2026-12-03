import { createInterface } from "node:readline";
import type { Readable, Writable } from "node:stream";
import { sanitize } from "../watch/sanitize.js";

/** Where a confirmation is asked: the terminal, unless a test swaps the parts. */
export const terminal: { input: Readable; output: Writable; interactive: () => boolean } = {
  input: process.stdin,
  output: process.stderr,
  interactive: () => Boolean(process.stdin.isTTY),
};

/**
 * Asks for `key` to be typed and answers whether it was, trimmed and in any case. The input ending before an answer
 * (Ctrl+D, an empty pipe) is a no. The answer is the first line, taken from the `line` event, which readline emits
 * before `close` even when both come at once; `question()` would lose that race, and would stay pending for good when
 * the input simply ends.
 */
export async function confirmByTyping(key: string, io: Pick<typeof terminal, "input" | "output"> = terminal): Promise<boolean> {
  const answer = await ask(`Type ${key} to confirm: `, io);
  return answer !== null && answer.trim().toUpperCase() === key.toUpperCase();
}

/** Asks `question` with `[y/N]` and answers whether it was y or yes; anything else, nothing included, is a no. */
export async function confirmYesNo(question: string, io: Pick<typeof terminal, "input" | "output"> = terminal): Promise<boolean> {
  const answer = await ask(`${question} [y/N] `, io);
  return answer !== null && ["y", "yes"].includes(answer.trim().toLowerCase());
}

/** The first line typed after `prompt`, which may name a key from the portal; null when the input ends first. */
async function ask(prompt: string, io: Pick<typeof terminal, "input" | "output">): Promise<string | null> {
  const lines = createInterface({ input: io.input, terminal: false });
  io.output.write(sanitize(prompt));
  const answer = await new Promise<string | null>((resolve) => {
    lines.once("line", resolve);
    lines.once("close", () => resolve(null));
  });
  lines.close();
  return answer;
}
