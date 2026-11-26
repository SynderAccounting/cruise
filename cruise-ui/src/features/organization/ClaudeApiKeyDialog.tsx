import { useState, type FormEvent } from "react";
import { X } from "lucide-react";
import { apiErrorMessage } from "@/shared/api/errorMessage";

/**
 * An Anthropic API key: Set key or Replace key on Organization settings → Connections → AI Engine API. The key is a password field,
 * never filled in — a page never holds one — and an empty one is refused here as on the server. Closes once [onSave] is
 * done; its error stays in the dialog.
 */
export function ClaudeApiKeyDialog({
  title,
  saveLabel,
  onSave,
  onClose,
}: {
  title: string;
  saveLabel: string;
  onSave: (key: string) => Promise<unknown>;
  onClose: () => void;
}) {
  const [key, setKey] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);

  const submit = (event: FormEvent) => {
    event.preventDefault();
    if (!key.trim()) return setError("Paste the new key: an empty one is refused.");
    setError(null);
    setSaving(true);
    onSave(key.trim()).then(
      () => onClose(),
      (err: unknown) => {
        setSaving(false);
        setError(apiErrorMessage(err, "Could not save the key."));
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
        aria-labelledby="claude-api-key-dialog-title"
        className="relative mx-4 w-full max-w-lg space-y-4 rounded-xl bg-surface p-6 shadow-xl"
        noValidate
      >
        <div className="flex items-center justify-between">
          <h3 id="claude-api-key-dialog-title" className="text-lg font-semibold text-gray-900">
            {title}
          </h3>
          <button type="button" onClick={onClose} aria-label="Close" className="rounded p-1 text-gray-400 hover:text-gray-600">
            <X className="h-5 w-5" />
          </button>
        </div>
        <label className="block">
          <span className="mb-1 block text-sm font-medium text-gray-700">API key</span>
          <input
            type="password"
            autoComplete="new-password"
            autoFocus
            placeholder="sk-ant-api03-..."
            value={key}
            onChange={(e) => setKey(e.target.value)}
            className="input w-full font-mono"
          />
        </label>
        <p className="text-[13px] text-gray-600">
          Make one in the Claude Console (platform.claude.com) → API keys. Sessions draw on the key's own credit and rate limits.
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
