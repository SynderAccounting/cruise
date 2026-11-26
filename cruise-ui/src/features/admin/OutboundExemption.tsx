import { useSetOutboundExempt } from "./hooks";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { useToast } from "@/shared/hooks/useToast";
import { cn } from "@/shared/ui/utils";

/**
 * Whether the organization's work may reach any address: its integrations — Jira, GitHub, the QA app —
 * and its git. Off, as for an organization nobody exempted, Cruise reaches only public https addresses for it: no
 * plain http, nothing on our own network or the cloud's metadata service. On is for an organization the platform trusts
 * with its own inner hosts. Each change is in the platform audit.
 */
export function OutboundExemption({ orgId, organization, exempt }: { orgId: string; organization: string; exempt: boolean }) {
  const set = useSetOutboundExempt();

  const toggle = () => {
    const enabled = !exempt;
    if (
      enabled &&
      !window.confirm(
        `Let ${organization}'s work reach any address? Its Jira, GitHub, QA app and git could then reach plain http addresses and hosts on Cruise's own network — for an organization you trust.`,
      )
    ) {
      return;
    }
    set.mutate(
      { id: orgId, enabled },
      {
        onError: (error) =>
          useToast.getState().add({ type: "error", title: "Not changed", message: apiErrorMessage(error, "Could not change the outbound address checks") }),
      },
    );
  };

  return (
    <section className="rounded-xl border border-gray-200 bg-surface p-5 md:col-span-2">
      <div className="flex items-center justify-between gap-4">
        <div className="min-w-0">
          <h3 className="text-base font-semibold text-gray-900">Outbound addresses</h3>
          <p className="mt-0.5 text-[13px] text-gray-500">
            {exempt
              ? `${organization}'s integrations and git may reach any address — plain http, hosts on Cruise's own network.`
              : `Cruise reaches only public https addresses for ${organization}'s integrations and git, as for every organization by default.`}
          </p>
        </div>
        <button
          type="button"
          role="switch"
          aria-checked={exempt}
          aria-label={`${organization} may reach any address`}
          disabled={set.isPending}
          onClick={toggle}
          className={cn(
            "relative inline-flex h-5 w-9 shrink-0 items-center rounded-full transition-colors disabled:opacity-50",
            exempt ? "bg-blue-600" : "bg-gray-200",
          )}
        >
          <span className={cn("inline-block h-3.5 w-3.5 transform rounded-full bg-white transition-transform", exempt ? "translate-x-4.5" : "translate-x-1")} />
        </button>
      </div>
    </section>
  );
}
