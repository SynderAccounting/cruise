import axios from "axios";
import { AlertTriangle } from "lucide-react";

/** Why a part of the Dashboard did not load — the server's own words where it gave any — and a way to ask again. */
export function SectionError({ what, error, onRetry }: { what: string; error: unknown; onRetry: () => void }) {
  const reason = axios.isAxiosError(error) ? (error.response?.data as { message?: string } | undefined)?.message ?? error.message : null;
  return (
    <div role="alert" className="flex flex-wrap items-center gap-x-3 gap-y-1 rounded-xl border border-red-200 bg-red-50 px-4 py-3 text-sm text-red-800">
      <AlertTriangle className="h-4 w-4 shrink-0" aria-hidden="true" />
      <span className="min-w-0 flex-1">
        Could not load {what}
        {reason ? `: ${reason}` : "."}
      </span>
      <button type="button" onClick={onRetry} className="font-semibold text-red-800 underline-offset-2 hover:underline">
        Try again
      </button>
    </div>
  );
}
