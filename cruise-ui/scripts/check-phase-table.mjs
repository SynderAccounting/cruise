// The guide's table of phases says what `src/features/delivery/phase-hints.json` says — the texts the task page shows.
//
//   node scripts/check-phase-table.mjs           fails when the table in the guide differs from the hints
//   node scripts/check-phase-table.mjs --write   writes the table from the hints into the guide
//
// The table sits between the guide's `<!-- phase-table -->` and `<!-- /phase-table -->` lines, which no reader sees.
import { readFileSync, writeFileSync } from "node:fs";
import { fileURLToPath } from "node:url";

const root = fileURLToPath(new URL("..", import.meta.url));
const hintsFile = `${root}src/features/delivery/phase-hints.json`;
const guideFile = `${root}src/features/delivery/delivery-guide.md`;
const START = "<!-- phase-table -->";
const END = "<!-- /phase-table -->";

/** A phase as people read it: RESEARCH is Research, TEST_RESULT is Test result. */
const label = (phase) => phase.charAt(0) + phase.slice(1).toLowerCase().replace(/_/g, " ");
const cell = (text) => text.replace(/\|/g, "\\|");

const hints = JSON.parse(readFileSync(hintsFile, "utf8"));
const table = [
  "| Phase | What Cruise does | What you do | Document |",
  "|---|---|---|---|",
  ...Object.entries(hints).map(
    ([phase, hint]) => `| **${label(phase)}** | ${cell(hint.cruise)} | ${cell(hint.you)} | ${hint.document ? `\`${hint.document}\`` : "—"} |`,
  ),
].join("\n");

const guide = readFileSync(guideFile, "utf8");
const start = guide.indexOf(START);
const end = guide.indexOf(END);
if (start < 0 || end < start) {
  console.error(`The guide has no ${START} … ${END} block for the table of phases.`);
  process.exit(1);
}
const written = guide.slice(start + START.length, end).trim();
if (process.argv.includes("--write")) {
  writeFileSync(guideFile, `${guide.slice(0, start + START.length)}\n${table}\n${guide.slice(end)}`);
} else if (written !== table) {
  console.error("The guide's table of phases differs from phase-hints.json: run node scripts/check-phase-table.mjs --write.");
  process.exit(1);
}
