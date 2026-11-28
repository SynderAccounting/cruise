import { useState, type FormEvent } from "react";
import { X } from "lucide-react";
import { apiErrorMessage } from "@/shared/api/errorMessage";

/**
 * A Claude token and whose account it is: Replace token on Organization settings → Connections → AI Engine API, Override and Edit on a project's
 * Claude subscription row. The token is a password field, never filled in — a page never holds one — and an empty one is
 * refused here as on the server. Closes once [onSave] is done; its error stays in the dialog.
 */
export function ClaudeTokenDialog({
  title,
  owner: initialOwner,
  saveLabel,
  onSave,
  onClose,
}: {
  title: string;
  owner: string;
  saveLabel: string;
  onSave: (token: string, owner: string) => Promise<unknown>;
  onClose: () => void;
}) {
  const [token, setToken] = useState("");
  const [owner, setOwner] = useState(initialOwner);
  const [error, setError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);

  const submit = (event: FormEvent) => {
    event.preventDefault();
    if (!token.trim()) return setError("Paste the new token: an empty one is refused.");
    if (!owner.trim()) return setError("Name whose Claude account the token belongs to: whose Claude plan the sessions use.");
    setError(null);
    setSaving(true);
    onSave(token.trim(), owner.trim()).then(
      () => onClose(),
      (err: unknown) => {
        setSaving(false);
        setError(apiErrorMessage(err, "Could not save the token."));
      },
    );
  };

  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center">
      <div className="absolute inset-0 bg-black/40 dark:bg-black/70" onClick={onClose} />
      <form
        onSubmit={submit}
        onKeyDown={(e) => e.key === "Escape" && onClose()}
        role="dialog"
        aria-modal="true"
        aria-labelledby="claude-token-dialog-title"
        className="relative mx-4 w-full max-w-lg space-y-4 rounded-xl bg-surface p-6 shadow-xl"
        noValidate
      >
        <div className="flex items-center justify-between">
          <h3 id="claude-token-dialog-title" className="text-lg font-semibold text-gray-900">
            {title}
          </h3>
          <button type="button" onClick={onClose} aria-label="Close" className="rounded p-1 text-gray-400 hover:text-gray-600">
            <X className="h-5 w-5" />
          </button>
        </div>
        <label className="block">
          <span className="mb-1 block text-sm font-medium text-gray-700">Token</span>
          <input
            type="password"
            autoComplete="new-password"
            autoFocus
            placeholder="sk-ant-oat01-..."
            value={token}
            onChange={(e) => setToken(e.target.value)}
            className="input w-full font-mono"
          />
        </label>
        <label className="block">
          <span className="mb-1 block text-sm font-medium text-gray-700">Owner</span>
          <input type="text" value={owner} maxLength={200} onChange={(e) => setOwner(e.target.value)} className="input w-full" />
        </label>
        <p className="text-[13px] text-gray-600">
          Make a new one with <code className="px-1 py-0.5 rounded bg-gray-100 font-mono text-xs">claude setup-token</code> while
          signed in to the owner's Claude account.
        </p>
        {error && (
          <p role="alert" className="whitespace-pre-line text-sm text-red-700">
            {error}
          </p>
        )}
        <div className="flex justify-end gap-2">
          <button type="button" onClick={onClose} className="rounded-lg bg-gray-100 px-4 py-2 text-sm font-medium text-gray-700 hover:bg-gray-200">
            Cancel
          </button>
          <button
            type="submit"
            disabled={saving}
            className="rounded-lg bg-blue-600 px-4 py-2 text-sm font-medium text-white hover:bg-blue-700 dark:hover:bg-blue-500 disabled:opacity-50"
          >
            {saving ? "Saving…" : saveLabel}
          </button>
        </div>
      </form>
    </div>
  );
}
