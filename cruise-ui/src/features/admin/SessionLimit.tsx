import { useState } from "react";
import type { AdminOrganizationDetail } from "./api";
import { useSetSessionLimit } from "./hooks";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { useToast } from "@/shared/hooks/useToast";

/** The pick's value for "the server's limit only": no limit of the organization's own. */
const SERVER_ONLY = "";

/**
 * How many agent sessions the organization may run at once on this server, of its own: 1 up to the
 * server's limit, or the server's limit only. A new organization starts with 1; more on request. Picked,
 * then saved with Save — a pick alone saves nothing, so stepping through the list with the arrow keys does not either —
 * and read at the organization's next start; sessions running now finish. A limit above the server's, set before the
 * server's was lowered, is offered as it is and held to the server's. Each change is in the platform audit.
 *
 * Moving between a limit and none asks first: the server's limit only gives the organization every slot of the server and
 * no cap of its chat replies; a number takes that away from one that had none.
 */
export function SessionLimit({ organization }: { organization: AdminOrganizationDetail }) {
  const set = useSetSessionLimit();
  const server = organization.platformSessionLimit;
  const saved = organization.sessionLimit;
  // What the pick starts from; the page keys this by the saved limit, so a save — or another admin's change read again —
  // starts it over.
  const [picked, setPicked] = useState(saved === null ? SERVER_ONLY : String(saved));

  const choices = Array.from({ length: Math.max(server, 1) }, (_, i) => i + 1);
  if (saved !== null && !choices.includes(saved)) choices.push(saved);
  const limit = picked === SERVER_ONLY ? null : Number(picked);
  const changed = limit !== saved;

  const save = () => {
    if (
      limit === null &&
      !window.confirm(
        `Give ${organization.name} the server's limit only? It may then run as many sessions as the whole server — ${server} — and its chat replies are not capped.`,
      )
    ) {
      return;
    }
    if (
      limit !== null &&
      saved === null &&
      !window.confirm(
        `Hold ${organization.name} to ${limit} concurrent session${limit === 1 ? "" : "s"}? It has the server's limit only now; a number of its own also caps its chat replies.`,
      )
    ) {
      return;
    }
    set.mutate(
      { id: organization.id, limit },
      {
        onError: (error) =>
          useToast.getState().add({ type: "error", title: "Not changed", message: apiErrorMessage(error, "Could not change the session limit") }),
      },
    );
  };

  return (
    <div className="flex flex-wrap items-center gap-x-3 gap-y-2">
      <select
        value={picked}
        onChange={(e) => setPicked(e.target.value)}
        disabled={set.isPending}
        aria-label={`Concurrent sessions of ${organization.name}`}
        className="input max-w-xs"
      >
        <option value={SERVER_ONLY}>The server's limit only ({server})</option>
        {choices.map((n) => (
          <option key={n} value={String(n)}>
            {n > server ? `${n} — held to the server's ${server}` : n}
          </option>
        ))}
      </select>
      <button
        type="button"
        onClick={save}
        disabled={!changed || set.isPending}
        className="inline-flex h-8 items-center rounded-lg bg-blue-600 px-3 text-[13px] font-medium text-white hover:bg-blue-700 dark:hover:bg-blue-500 disabled:bg-gray-100 disabled:text-gray-400"
      >
        Save
      </button>
      {changed && (
        <button
          type="button"
          onClick={() => setPicked(saved === null ? SERVER_ONLY : String(saved))}
          disabled={set.isPending}
          className="inline-flex h-8 items-center rounded-lg border border-gray-300 bg-surface px-3 text-[13px] font-medium text-gray-700 hover:bg-gray-50"
        >
          Cancel
        </button>
      )}
      <span className="text-[13px] text-gray-500">In use now: {organization.sessionsInUse}</span>
    </div>
  );
}
