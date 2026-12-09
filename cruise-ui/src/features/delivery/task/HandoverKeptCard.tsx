import { useState } from "react";
import { FileText } from "lucide-react";
import type { DeliveryTask, HandoverKeptView } from "../api";
import { useDecideKeptHandoverField } from "../hooks";
import { apiErrorMessage } from "@/shared/api/errorMessage";

/**
 * The QA hand-over fields Cruise left as a person wrote them on the Jira issue: a field that held someone's text is never
 * written over or added to, so whatever reads it finds one author's text. Each shows Cruise's own version, with Replace in
 * Jira — Cruise's text over the person's — and Keep as it is; either ends what the card shows of the field.
 */
export function HandoverKeptCard({ task }: { task: DeliveryTask }) {
  const kept = task.handoverKept ?? [];
  if (kept.length === 0) return null;
  return (
    <section aria-label="Hand-over fields kept as written" className="rounded-xl border border-changed-border bg-surface p-4">
      <h2 className="mb-1 inline-flex items-center gap-1.5 text-[15px] font-semibold text-fg">
        <FileText className="h-4 w-4 text-changed" aria-hidden="true" /> Hand-over fields kept as written in Jira
      </h2>
      <p className="mb-3 text-[13px] text-fg-2">
        Someone had already written these fields on the Jira issue, so the hand-over left them as they are and added nothing.
      </p>
      <div className="space-y-3">
        {kept.map((field) => (
          <KeptField key={field.field} taskId={task.id} field={field} />
        ))}
      </div>
    </section>
  );
}

function KeptField({ taskId, field }: { taskId: string; field: HandoverKeptView }) {
  const decide = useDecideKeptHandoverField();
  const [error, setError] = useState<string | null>(null);
  const choose = (replace: boolean) => {
    setError(null);
    decide.mutate({ id: taskId, field: field.field, replace }, { onError: (err) => setError(apiErrorMessage(err, `Could not save the choice for ${field.label}.`)) });
  };
  return (
    <div className="rounded-lg border border-border-soft bg-surface-2 p-3">
      <p className="text-[13px] font-semibold text-fg">{field.label}</p>
      <details className="mt-1 text-[13px]">
        <summary className="cursor-pointer text-link">Cruise's version</summary>
        <pre className="mt-1.5 whitespace-pre-wrap rounded bg-surface p-2 font-sans text-[13px] text-fg-2 [overflow-wrap:anywhere]">{field.text}</pre>
      </details>
      <div className="mt-2 flex flex-wrap gap-2">
        <button
          type="button"
          onClick={() => choose(true)}
          disabled={decide.isPending}
          className="rounded-lg bg-blue-600 px-3 py-1.5 text-[13px] font-medium text-white hover:bg-blue-700 dark:hover:bg-blue-500 disabled:opacity-50"
        >
          Replace in Jira
        </button>
        <button
          type="button"
          onClick={() => choose(false)}
          disabled={decide.isPending}
          className="rounded-lg border border-border-strong bg-surface px-3 py-1.5 text-[13px] font-medium text-fg-2 hover:bg-surface-2 disabled:opacity-50"
        >
          Keep as it is
        </button>
      </div>
      {error && (
        <p role="alert" className="mt-2 whitespace-pre-line text-[13px] text-danger">
          {error}
        </p>
      )}
    </div>
  );
}
