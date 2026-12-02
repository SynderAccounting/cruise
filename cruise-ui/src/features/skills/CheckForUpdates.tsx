import { Loader2 } from "lucide-react";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { Refusal } from "@/shared/ui/Refusal";
import { cn } from "@/shared/ui/utils";
import type { UpdateCheckRun } from "./hooks";
import { formatMoment, fromSource, lastChecked, newerCommit } from "./library";
import type { SkillCollection } from "./types";

/**
 * Check for updates, in the library's toolbar while it holds a GitHub or plugin collection: reads the newest commit of each,
 * installing nothing. Refused ([refusal]), it stays in sight, inert, and says why.
 */
export function CheckUpdatesButton({ check, refusal }: { check: UpdateCheckRun; refusal: string | null }) {
  const busy = check.isPending;
  return (
    <Refusal reason={refusal}>
      {(refused) => (
        <button
          type="button"
          {...refused}
          onClick={() => !refusal && !busy && check.mutate()}
          disabled={busy}
          className={cn(
            "inline-flex h-11 items-center gap-2 rounded-lg border border-gray-300 bg-surface px-4 text-sm font-medium text-gray-800 tablet:h-10",
            refusal || busy ? "cursor-not-allowed opacity-60" : "hover:bg-gray-50",
          )}
        >
          {busy && <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />}
          {busy ? "Checking…" : "Check for updates"}
        </button>
      )}
    </Refusal>
  );
}

/** "a", "a and b", "a, b and c". */
function names(list: readonly string[]): string {
  return list.length <= 1 ? list.join("") : `${list.slice(0, -1).join(", ")} and ${list[list.length - 1]}`;
}

/**
 * Under the toolbar, what Check for updates found: when it checked, which collections have a newer commit — their cards
 * offer it — and each collection it could not read, and why. Before a check here, when the last one was, if ever.
 */
export function CheckUpdatesResult({ check, collections }: { check: UpdateCheckRun; collections: readonly SkillCollection[] }) {
  if (check.error) {
    return (
      <p role="alert" className="whitespace-pre-line rounded-lg border border-red-200 bg-red-50 px-4 py-3 text-sm text-red-800">
        {apiErrorMessage(check.error, "The collections were not checked for updates.")}
      </p>
    );
  }
  if (!check.data) {
    const last = formatMoment(lastChecked(collections));
    return last ? <p className="text-[13px] text-gray-600">Updates last checked {last}.</p> : null;
  }
  // When this check ran: a collection it could not read keeps the time it was last read.
  const when = formatMoment(new Date(check.submittedAt).toISOString());
  const newer = collections.filter((collection) => newerCommit(collection) !== null).map((collection) => collection.name);
  const { problems } = check.data;
  const named = new Map(collections.map((collection) => [collection.id, collection.name]));
  const found =
    newer.length > 0
      ? `${names(newer)} ${newer.length === 1 ? "has a newer commit: its card offers" : "have newer commits: their cards offer"} the update.`
      : problems.length === 0
        ? "every collection is at its newest commit."
        : problems.length >= collections.filter(fromSource).length
          ? "no collection could be read."
          : "no other collection has a newer commit.";
  return (
    <div
      role="status"
      className={cn(
        "rounded-lg border px-4 py-3 text-sm",
        problems.length > 0 ? "border-amber-200 bg-amber-50 text-amber-900" : "border-gray-200 bg-surface text-gray-700",
      )}
    >
      <p>
        Checked{when ? ` ${when}` : ""}: {found}
      </p>
      {problems.length > 0 && (
        <ul className="mt-1.5 list-disc space-y-1 pl-5">
          {problems.map((problem) => (
            <li key={problem.collectionId} className="[overflow-wrap:anywhere]">
              {named.get(problem.collectionId) ?? "A collection"} could not be checked: {problem.reason}
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
