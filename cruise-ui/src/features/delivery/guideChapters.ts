/** The guide's chapters about QA, by their heading lines: an organization without QA is not shown them. */
const QA_CHAPTERS = ["### The QA hand-over", "### QA environment", "## 6. Starting QA"];

/**
 * [markdown] without the chapters whose heading line is one of [headings] — each up to the next heading of its level or a
 * higher one. A `#` line inside a fenced code block is no heading.
 */
export function withoutChapters(markdown: string, headings: string[]): string {
  const kept: string[] = [];
  let skipping = 0; // the level of the chapter being left out; 0 while keeping
  let inFence = false;
  for (const line of markdown.split("\n")) {
    if (line.trimStart().startsWith("```")) inFence = !inFence;
    const level = inFence ? 0 : (/^(#{1,6}) /.exec(line)?.[1].length ?? 0);
    if (skipping > 0 && level > 0 && level <= skipping) skipping = 0;
    if (skipping === 0 && level > 0 && headings.includes(line.trim())) skipping = level;
    if (skipping === 0) kept.push(line);
  }
  return kept.join("\n");
}

/** The delivery guide for an organization without QA: its QA chapters left out. */
export function withoutQaChapters(markdown: string): string {
  return withoutChapters(markdown, QA_CHAPTERS);
}

/**
 * [markdown] without the lines that mark where the table of phases is (`scripts/check-phase-table.mjs`): GitHub hides them,
 * the portal's renderer would show them as text.
 */
export function withoutTableMarkers(markdown: string): string {
  return markdown.replace(/^<!-- \/?phase-table -->\n/gm, "");
}
