import { useSetEngineSubscriptions } from "./hooks";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { useToast } from "@/shared/hooks/useToast";
import { cn } from "@/shared/ui/utils";

/**
 * Whether the organization's projects may run Codex and Gemini by subscription: their
 * subscription is a login kept on Cruise's server — the CLI's own sign-in in a project's home — not a credential the
 * organization set. Off, as for an organization nobody allowed it, they run here by their API keys, and the
 * organization's own subscriptions run through its own agents. Each change is in the platform audit.
 */
export function EngineSubscriptions({ orgId, organization, allowed }: { orgId: string; organization: string; allowed: boolean }) {
  const set = useSetEngineSubscriptions();

  const toggle = () => {
    const enabled = !allowed;
    if (
      enabled &&
      !window.confirm(
        `Let ${organization}'s projects run Codex and Gemini by subscription? They would run on a login kept on Cruise's server — for an organization whose login that is.`,
      )
    ) {
      return;
    }
    set.mutate(
      { id: orgId, enabled },
      {
        onError: (error) =>
          useToast.getState().add({ type: "error", title: "Not changed", message: apiErrorMessage(error, "Could not change Codex and Gemini by subscription") }),
      },
    );
  };

  return (
    <section className="rounded-xl border border-gray-200 bg-surface p-5 md:col-span-2">
      <div className="flex items-center justify-between gap-4">
        <div className="min-w-0">
          <h3 className="text-base font-semibold text-gray-900">Codex and Gemini by subscription</h3>
          <p className="mt-0.5 text-[13px] text-gray-500">
            {allowed
              ? `${organization}'s projects may run Codex and Gemini by subscription — a login kept on Cruise's server.`
              : `${organization}'s projects run Codex and Gemini by their API keys, as every organization's do by default.`}
          </p>
        </div>
        <button
          type="button"
          role="switch"
          aria-checked={allowed}
          aria-label={`${organization} may run Codex and Gemini by subscription`}
          disabled={set.isPending}
          onClick={toggle}
          className={cn(
            "relative inline-flex h-5 w-9 shrink-0 items-center rounded-full transition-colors disabled:opacity-50",
            allowed ? "bg-blue-600" : "bg-gray-200",
          )}
        >
          <span className={cn("inline-block h-3.5 w-3.5 transform rounded-full bg-white transition-transform", allowed ? "translate-x-4.5" : "translate-x-1")} />
        </button>
      </div>
    </section>
  );
}
