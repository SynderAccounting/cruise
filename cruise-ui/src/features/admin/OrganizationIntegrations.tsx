import type { AdminOrganizationIntegration } from "./api";
import { useSetOrganizationIntegration } from "./hooks";
import { formatDate } from "./format";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { useToast } from "@/shared/hooks/useToast";
import { cn } from "@/shared/ui/utils";

/** Since when, and by whom, the organization is allowed it — empty for the migration's own. */
function allowedSince(integration: AdminOrganizationIntegration): string {
  return `${integration.enabledAt ? ` since ${formatDate(integration.enabledAt)}` : ""}${integration.enabledBy ? ` by ${integration.enabledBy}` : ""}`;
}

/** What the row says under the integration's name: whether the platform restricts it, and what the switch means for it. */
function explanation(integration: AdminOrganizationIntegration, organization: string): string {
  if (integration.restricted) {
    return integration.enabled ? `Allowed${allowedSince(integration)}.` : `Hidden from ${organization}: its settings stay, unused.`;
  }
  return integration.enabled
    ? `Every organization may use it. Allowed ahead${allowedSince(integration)}: ${organization} keeps it if the platform restricts it.`
    : `Every organization may use it. ${organization} would lose it if the platform restricts it.`;
}

/**
 * Every integration the platform may restrict (Platform settings → Integrations), for one organization:
 * **Available** or not now, a **Restricted** badge where the platform restricts it, and the switch that allows it to the
 * organization — for one not restricted yet, ahead of time, so restricting it later takes nothing from it. An integration it
 * may not use is hidden from its Connections, its project settings and its Sources tab; what it saved stays and comes back
 * once it is allowed again. Jira, GitHub, Files and the Claude subscription are never restricted and are not listed.
 */
export function OrganizationIntegrations({
  orgId,
  organization,
  integrations,
}: {
  orgId: string;
  organization: string;
  integrations: AdminOrganizationIntegration[];
}) {
  const set = useSetOrganizationIntegration(orgId);

  const toggle = (integration: AdminOrganizationIntegration) => {
    const enabled = !integration.enabled;
    if (
      !enabled &&
      integration.restricted &&
      !window.confirm(
        `Take ${integration.title} from ${organization}? Its card, settings and source connector are hidden from them and stop being used; what they saved stays.`,
      )
    ) {
      return;
    }
    set.mutate(
      { integration: integration.id, enabled },
      {
        onError: (error) =>
          useToast.getState().add({ type: "error", title: "Not changed", message: apiErrorMessage(error, `Could not change ${integration.title}`) }),
      },
    );
  };

  return (
    <section className="rounded-xl border border-gray-200 bg-surface p-5 md:col-span-2">
      <div className="flex flex-wrap items-baseline justify-between gap-2">
        <h3 className="text-base font-semibold text-gray-900">Integrations</h3>
        <span className="text-xs font-medium text-gray-500">Allowed when restricted</span>
      </div>
      <p className="mt-0.5 text-[13px] text-gray-500">
        An integration the platform restricts is available only to the organizations allowed it. Allowing one before it is
        restricted keeps it here once it is.
      </p>
      <ul className="mt-2 divide-y divide-gray-100">
        {integrations.map((integration) => (
          <li key={integration.id} className="flex items-center justify-between gap-4 py-2.5">
            <div className="min-w-0">
              <div className="flex flex-wrap items-center gap-2">
                <p className="text-sm font-medium text-gray-900">{integration.title}</p>
                <span
                  className={cn(
                    "inline-flex rounded-full px-2 py-0.5 text-xs font-semibold",
                    integration.available ? "bg-emerald-50 text-emerald-700" : "bg-gray-100 text-gray-600",
                  )}
                >
                  {integration.available ? "Available" : "Not available"}
                </span>
                {integration.restricted && (
                  <span className="inline-flex rounded-full bg-amber-50 px-2 py-0.5 text-xs font-semibold text-amber-800">Restricted</span>
                )}
              </div>
              <p className="mt-0.5 text-xs text-gray-500">{explanation(integration, organization)}</p>
            </div>
            <button
              type="button"
              role="switch"
              aria-checked={integration.enabled}
              aria-label={`${integration.title} allowed to ${organization} when restricted`}
              disabled={set.isPending}
              onClick={() => toggle(integration)}
              className={cn(
                "relative inline-flex h-5 w-9 shrink-0 items-center rounded-full transition-colors disabled:opacity-50",
                integration.enabled ? "bg-blue-600" : "bg-gray-200",
              )}
            >
              <span
                className={cn(
                  "inline-block h-3.5 w-3.5 transform rounded-full bg-white transition-transform",
                  integration.enabled ? "translate-x-4.5" : "translate-x-1",
                )}
              />
            </button>
          </li>
        ))}
      </ul>
    </section>
  );
}
