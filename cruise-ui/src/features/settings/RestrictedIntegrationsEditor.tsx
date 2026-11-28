import { useAdminIntegrations } from "@/features/admin/hooks";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { parseJson } from "./values";

/**
 * `platform.restricted-integrations` (Platform settings → Integrations): a box per integration the platform may restrict,
 * from the server's catalog — the names are never the page's own. Jira, GitHub, Files and the Claude subscription are not
 * offered: the portal cannot work without them. Stored as a JSON array of names, such as `["DATA_API"]`.
 *
 * Ticking one the platform does not restrict yet warns of the organizations that saved settings of it and are not allowed
 * it: they lose it on save, unless it is allowed to them on their page first.
 */
export function RestrictedIntegrationsEditor({ value, onChange }: { value: string; onChange: (value: string) => void }) {
  const { data: catalog, error, isLoading } = useAdminIntegrations();
  const parsed = parseJson(value);
  const selected = Array.isArray(parsed) ? parsed.map((name) => String(name).toUpperCase()) : [];

  if (isLoading) return <p className="text-sm text-gray-500">Loading the integrations…</p>;
  if (!catalog) return <p className="text-sm text-red-700">{apiErrorMessage(error, "Could not read the integrations")}</p>;

  const restrictable = catalog.filter((integration) => integration.restrictable);
  const toggle = (name: string, on: boolean) => {
    const next = on ? [...selected, name] : selected.filter((n) => n !== name);
    // In the catalog's order, as the server stores it.
    onChange(JSON.stringify(catalog.map((integration) => integration.id).filter((id) => next.includes(id))));
  };

  return (
    <div className="space-y-2">
      {restrictable.map((integration) => {
        const checked = selected.includes(integration.id);
        const losing = checked && !integration.restricted ? integration.organizationsWithSettings.filter((o) => !o.enabled) : [];
        return (
          <div key={integration.id} className="rounded-md border border-gray-200 p-2.5 hover:bg-gray-50">
            <label className="flex items-start gap-2.5 cursor-pointer">
              <input type="checkbox" className="mt-0.5" checked={checked} onChange={() => toggle(integration.id, !checked)} />
              <span>
                <span className="block text-sm text-gray-900">{integration.title}</span>
                <span className="block text-xs text-gray-500">
                  {checked
                    ? "Only the organizations allowed it (Organizations → an organization's page → Integrations) see and use it."
                    : "Every organization may connect it."}
                </span>
              </span>
            </label>
            {losing.length > 0 && (
              <p role="alert" className="mt-2 ml-6 rounded-md border border-amber-200 bg-amber-50 p-2 text-xs text-amber-800">
                These organizations will lose it unless you allow it on their page first: {losing.map((o) => o.name).join(", ")}.
              </p>
            )}
          </div>
        );
      })}
    </div>
  );
}
