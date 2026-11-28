import { useState, type FormEvent } from "react";
import { Loader2 } from "lucide-react";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import type { Organization } from "./api";
import { useUpdateOrganization } from "./hooks";

/**
 * Organization settings → Profile: the organization's name and website, which its managers change; its
 * slug and status, which they read. Saved together; an error stays beside the form.
 */
export function OrgProfileTab({ organization }: { organization: Organization }) {
  const [name, setName] = useState(organization.name);
  const [website, setWebsite] = useState(organization.website ?? "");
  const [error, setError] = useState<string | null>(null);
  const [saved, setSaved] = useState(false);
  const update = useUpdateOrganization();
  const changed = name.trim() !== organization.name || website.trim() !== (organization.website ?? "");

  const submit = (event: FormEvent) => {
    event.preventDefault();
    setError(null);
    setSaved(false);
    if (!name.trim()) {
      setError("The organization's name cannot be empty.");
      return;
    }
    update.mutate(
      { name: name.trim(), website: website.trim() },
      {
        onSuccess: (updated) => {
          setName(updated.name);
          setWebsite(updated.website ?? "");
          setSaved(true);
        },
        onError: (err) => setError(apiErrorMessage(err, "Could not save the profile.")),
      },
    );
  };

  return (
    <form onSubmit={submit} className="bg-surface border border-gray-200 rounded-xl p-6 space-y-5 max-w-[720px]" noValidate>
      <div>
        <h3 className="text-base font-semibold text-gray-900">Profile</h3>
        <p className="mt-0.5 text-sm text-gray-600">How the organization is named across the portal.</p>
      </div>
      <label className="block">
        <span className="block text-sm font-medium text-gray-700">Name</span>
        <input
          className="input mt-1 w-full"
          value={name}
          maxLength={200}
          required
          onChange={(e) => setName(e.target.value)}
          aria-invalid={error !== null && !name.trim()}
        />
      </label>
      <label className="block">
        <span className="block text-sm font-medium text-gray-700">
          Website <span className="font-normal text-gray-500">(optional)</span>
        </span>
        <input
          className="input mt-1 w-full"
          type="url"
          inputMode="url"
          placeholder="https://example.com"
          value={website}
          maxLength={255}
          onChange={(e) => setWebsite(e.target.value)}
        />
      </label>
      <dl className="grid grid-cols-[max-content_1fr] gap-x-6 gap-y-2 text-sm">
        <dt className="text-gray-600">Slug</dt>
        <dd className="text-gray-900">
          <code className="px-1.5 py-0.5 rounded-md bg-gray-100 font-mono text-[13px]">{organization.slug}</code>
          <span className="ml-2 text-gray-500">used in the organization's internal paths; it does not change</span>
        </dd>
        <dt className="text-gray-600">Status</dt>
        <dd className="text-gray-900">{organization.status.charAt(0) + organization.status.slice(1).toLowerCase()}</dd>
      </dl>
      {error && (
        <p role="alert" className="rounded-lg border border-red-200 bg-red-50 px-3 py-2 text-sm text-red-800">
          {error}
        </p>
      )}
      <div className="flex items-center gap-3">
        <button
          type="submit"
          disabled={!changed || update.isPending}
          className="inline-flex items-center gap-2 h-9 px-4 rounded-lg bg-blue-600 text-sm font-medium text-white hover:bg-blue-700 dark:hover:bg-blue-500 disabled:opacity-50"
        >
          {update.isPending && <Loader2 className="w-4 h-4 animate-spin" aria-hidden="true" />}
          Save
        </button>
        {saved && !changed && (
          <span role="status" className="text-sm text-green-700">
            Saved
          </span>
        )}
      </div>
    </form>
  );
}
