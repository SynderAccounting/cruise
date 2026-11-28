import { useState } from "react";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { Refusal } from "@/shared/ui/Refusal";
import { cn } from "@/shared/ui/utils";
import type { DeliveryTask } from "./api";
import { useLinkItem, useUnlinkItem } from "./hooks";

/**
 * "Also" on the task card: every tracker item linked to this task besides the one it was made from.
 * Unlink says the task and that item are different work for good; Link… adds one by hand — a GitHub issue
 * ("org/repo#123" or its URL) or a Jira key ("ACME-1502").
 */
export function TaskLinks({ task }: { task: DeliveryTask }) {
  const linkItem = useLinkItem();
  const unlinkItem = useUnlinkItem();
  const [confirming, setConfirming] = useState<string | null>(null);
  const [linking, setLinking] = useState(false);
  const [item, setItem] = useState("");
  const [error, setError] = useState<string | null>(null);

  const others = task.links.filter((l) => !l.primary);
  // Why you may not act on the task at all, by the server's rule: Link… and Unlink say it.
  const refusal = task.actionRefusal ?? null;

  const submit = async () => {
    setError(null);
    try {
      await linkItem.mutateAsync({ id: task.id, item: item.trim() });
      setItem("");
      setLinking(false);
    } catch (err) {
      setError(apiErrorMessage(err, "Could not link that."));
    }
  };

  return (
    <section aria-labelledby="task-links-also" className="rounded-xl border border-border bg-surface p-4">
      <h3 id="task-links-also" className="mb-2 text-[15px] font-semibold text-fg">
        Also
      </h3>
      <div className="flex flex-wrap items-center gap-2">
        {others.length === 0 && !linking && <p className="text-sm text-gray-400">Nothing else linked to this task.</p>}
        {others.map((link) => (
          <span key={link.id} className="inline-flex items-center gap-1.5 rounded bg-gray-100 px-2 py-1 text-xs text-gray-700">
            {link.url ? (
              <a href={link.url} target="_blank" rel="noopener noreferrer" className="font-mono text-blue-700 hover:underline">
                {link.externalId} ↗
              </a>
            ) : (
              <span className="font-mono">{link.externalId} ↗</span>
            )}
            {link.state !== "OPEN" && (
              <span className="text-gray-400">({link.state === "CLOSED" ? "closed" : "deleted"})</span>
            )}
            {confirming === link.id ? (
              <span className="inline-flex items-center gap-1">
                <span className="text-gray-500">Unlink?</span>
                <button
                  type="button"
                  onClick={() => unlinkItem.mutate({ id: task.id, linkId: link.id }, { onSettled: () => setConfirming(null) })}
                  disabled={unlinkItem.isPending}
                  className="font-medium text-red-700 hover:underline disabled:opacity-50"
                >
                  Yes
                </button>
                <button type="button" onClick={() => setConfirming(null)} className="text-gray-500 hover:underline">
                  No
                </button>
              </span>
            ) : (
              <Refusal reason={refusal}>
                {(refused) => (
                  <button
                    type="button"
                    {...refused}
                    onClick={() => !refusal && setConfirming(link.id)}
                    className={cn(refusal ? "cursor-not-allowed text-gray-400" : "text-gray-500 hover:text-red-700 hover:underline")}
                  >
                    Unlink
                  </button>
                )}
              </Refusal>
            )}
          </span>
        ))}
        {!linking && (
          <Refusal reason={refusal}>
            {(refused) => (
              <button
                type="button"
                {...refused}
                onClick={() => {
                  if (refusal) return;
                  setLinking(true);
                  setError(null);
                }}
                className={cn("text-xs font-medium", refusal ? "cursor-not-allowed text-gray-400" : "text-blue-700 hover:underline")}
              >
                Link…
              </button>
            )}
          </Refusal>
        )}
      </div>
      {linking && (
        <div className="mt-2 flex items-center gap-2">
          <input
            value={item}
            onChange={(e) => setItem(e.target.value)}
            placeholder="org/repo#123 or ACME-1502"
            autoFocus
            className="input h-8 max-w-xs py-1 text-xs"
          />
          <button
            type="button"
            onClick={() => void submit()}
            disabled={linkItem.isPending || !item.trim()}
            className="rounded-lg bg-blue-600 px-3 py-1 text-xs font-medium text-white hover:bg-blue-700 dark:hover:bg-blue-500 disabled:opacity-50"
          >
            {linkItem.isPending ? "Linking…" : "Link"}
          </button>
          <button
            type="button"
            onClick={() => {
              setLinking(false);
              setItem("");
              setError(null);
            }}
            className="text-xs text-gray-500 hover:underline"
          >
            Cancel
          </button>
        </div>
      )}
      {error && <p className="mt-1 text-xs text-red-700">{error}</p>}
    </section>
  );
}
