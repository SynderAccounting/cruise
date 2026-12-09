import { useMemo } from "react";
import { StatusMapEditor, type StatusRow } from "./StatusMapEditor";
import { useQaAvailable } from "@/features/organization/hooks";

const ROWS: StatusRow[] = [
  { key: "workStart", label: "Work started", tip: "Set at the start of work — the beginning of the RESEARCH phase (the first phase)." },
  { key: "implementDone", label: "Ready for review (entering Review)", tip: "Set when the task enters the REVIEW phase — the same moment the portal requests the reviewers. Finishing IMPLEMENT only opens the pull request; the phase does not move until somebody accepts it." },
  {
    key: "reviewBotsDone",
    label: "Review bots finished",
    tip: "Set in REVIEW once every review bot asked on the pull requests has reviewed them and Cruise has answered their comments — or once Wait for review bots is over. Leave Ready for review (entering Review) empty to keep the issue where it is until then.",
  },
  { key: "reviewActivity", label: "Review activity", tip: "Set when a person reviews a pull request or comments on its code — not a review bot, not Cruise, not the pull request's author." },
  { key: "reviewReady", label: "Ready / approved", tip: "Set when the review is complete and the task is ready for QA — the pull requests reached the approval threshold, or somebody approved the REVIEW phase on the card." },
  { key: "qaStarted", label: "QA started (deploying/testing)", tip: "Set when Start QA is clicked on a QA-phase task — by hand, or deployed on a test server." },
  { key: "rework", label: "QA rework (bug-fix trigger)", tip: "Status that QA sets when bugs are found. When a QA task's issue is in this status (or has bug sub-tasks), the QA bug-fix automation opens a fix PR per bug." },
  { key: "done", label: "Task done (merged to prod)", tip: "Status set when the task reaches the final DONE phase on the portal — i.e. the work is merged to production." },
];

/** What "Ready / approved" means where no QA follows the review. */
const REVIEW_READY_WITHOUT_QA =
  "Set when the review is complete — the pull requests reached the approval threshold, or somebody approved the REVIEW phase on the card.";

/** The steps only an organization with QA has: without it a task ends at Review, and nothing starts QA or sends it back. */
const QA_STEPS = ["qaStarted", "rework"];

/**
 * The Jira status of each step of a task (`delivery.jira-status-map`), as the project names them. An organization without
 * QA is not asked about the QA steps; a status saved for one of them stays as it was saved.
 */
export function JiraStatusMapEditor(props: { value: string; onChange: (json: string) => void; disabled?: boolean; project: string }) {
  const qa = useQaAvailable();
  const rows = useMemo(
    () => (qa ? ROWS : ROWS.filter((row) => !QA_STEPS.includes(row.key)).map((row) => (row.key === "reviewReady" ? { ...row, tip: REVIEW_READY_WITHOUT_QA } : row))),
    [qa],
  );
  return <StatusMapEditor rows={rows} {...props} />;
}
