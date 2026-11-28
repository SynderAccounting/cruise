import { Loader2 } from "lucide-react";
import { apiErrorMessage } from "@/shared/api/errorMessage";

/** A settings page while its view loads — or the error that stopped it, with Retry. */
export function ViewStatus({ error, retry, what }: { error: unknown; retry: () => void; what: string }) {
  if (!error) {
    return (
      <div className="flex items-center gap-2 text-sm text-gray-500">
        <Loader2 className="w-4 h-4 animate-spin" /> Loading…
      </div>
    );
  }
  return (
    <div className="flex flex-wrap items-center gap-3 rounded-lg border border-red-200 bg-red-50 px-4 py-3 text-sm text-red-800">
      <span className="whitespace-pre-line">{apiErrorMessage(error, `Could not load ${what}.`)}</span>
      <button type="button" onClick={retry} className="font-medium text-red-900 underline">
        Retry
      </button>
    </div>
  );
}
