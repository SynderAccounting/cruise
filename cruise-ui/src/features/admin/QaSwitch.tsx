import { useSetQa } from "./hooks";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { useToast } from "@/shared/hooks/useToast";
import { cn } from "@/shared/ui/utils";

/**
 * Whether the organization has QA: the phases Preparation, Testing and Test result after Review, with the QA role, the QA
 * settings and the QA agents. Off, as a new organization starts, its tasks end at Review and no page shows a QA phase.
 * The organization's manager has the same switch under Organization settings; a project of it may have QA switched off
 * for itself. Turning it off is refused while one of its tasks is being tested — the reason is shown. Each change is in
 * the platform audit.
 */
export function QaSwitch({ orgId, organization, enabled }: { orgId: string; organization: string; enabled: boolean }) {
  const set = useSetQa();

  const toggle = () => {
    set.mutate(
      { id: orgId, enabled: !enabled },
      { onError: (error) => useToast.getState().add({ type: "error", title: "Not changed", message: apiErrorMessage(error, "Could not change QA") }) },
    );
  };

  return (
    <section className="rounded-xl border border-gray-200 bg-surface p-5 md:col-span-2">
      <div className="flex items-center justify-between gap-4">
        <div className="min-w-0">
          <h3 className="text-base font-semibold text-gray-900">QA phases</h3>
          <p className="mt-0.5 text-[13px] text-gray-500">
            {enabled
              ? `${organization}'s tasks go on to QA after Review — Preparation, Testing, Test result — and it has the QA role, the QA settings and the QA agents.`
              : `${organization}'s tasks end at Review: no page of it shows a QA phase.`}
          </p>
        </div>
        <button
          type="button"
          role="switch"
          aria-checked={enabled}
          aria-label={`${organization} has the QA phases`}
          disabled={set.isPending}
          onClick={toggle}
          className={cn(
            "relative inline-flex h-5 w-9 shrink-0 items-center rounded-full transition-colors disabled:opacity-50",
            enabled ? "bg-blue-600" : "bg-gray-200",
          )}
        >
          <span className={cn("inline-block h-3.5 w-3.5 transform rounded-full bg-white transition-transform", enabled ? "translate-x-4.5" : "translate-x-1")} />
        </button>
      </div>
    </section>
  );
}
