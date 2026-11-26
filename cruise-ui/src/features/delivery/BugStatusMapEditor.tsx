import { StatusMapEditor, type StatusRow } from "./StatusMapEditor";

const ROWS: StatusRow[] = [
  { key: "fixStart", label: "Fix started", tip: "Set on the bug when the AI fix session starts." },
  { key: "fixPrOpen", label: "Fix PR opened", tip: "Set on the bug when the fix PR has been opened." },
  { key: "reviewActivity", label: "Fix PR approved (first approval)", tip: "Set on the bug when the fix PR gets its first approval." },
  { key: "fixMerged", label: "Fix PR merged", tip: "Set on the bug when the fix PR is merged (reached the approval threshold)." },
  { key: "rework", label: "Still broken (re-queues the fix)", tip: "Status QA sets on a bug that is still broken after its fix was merged. A bug in this status gets a fresh fix attempt." },
];

/** The Jira status of each step of a QA bug's fix (`delivery.bug-status-map`), as the project names them. */
export function BugStatusMapEditor(props: { value: string; onChange: (json: string) => void; disabled?: boolean; project: string }) {
  return <StatusMapEditor rows={ROWS} {...props} />;
}
