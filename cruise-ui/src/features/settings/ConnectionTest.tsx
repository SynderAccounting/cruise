import { CheckCircle, Loader2, XCircle } from "lucide-react";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { Tooltip } from "@/shared/ui/Tooltip";
import { useConnectionCheck } from "./hooks";

/**
 * The "Test connection" button by itself: asks for the connection's check again ([onTest]) — whatever it stands on shows
 * the answer. [blocked] says why it cannot run now (changes typed but not saved: the test reads the saved values).
 */
export function ConnectionTestButton({ testing, onTest, label = "Test connection", blocked }: { testing: boolean; onTest: () => void; label?: string; blocked?: string }) {
  return (
    <span className="inline-flex items-center gap-2">
      {blocked && <span className="text-xs text-changed">{blocked}</span>}
      <button
        type="button"
        onClick={onTest}
        disabled={testing || !!blocked}
        className="inline-flex items-center gap-1.5 h-8 px-3 text-[13px] font-medium text-gray-700 bg-surface border border-gray-300 rounded-lg hover:bg-gray-50 disabled:opacity-50 transition-colors whitespace-nowrap"
      >
        {testing && <Loader2 className="w-3.5 h-3.5 animate-spin" />}
        {testing ? "Testing..." : label}
      </button>
    </span>
  );
}

/**
 * "Test connection" for connection [name] where no card shows its state — a row of a list: as the open project uses it —
 * its own value where it overrides its organization's — or, with [level] ORG, as the organization has it set. Asked only
 * when pressed; the answer stays beside the button, with why on a failure.
 */
export function ConnectionTest({ name, level, label = "Test connection" }: { name: string; level?: "ORG"; label?: string }) {
  const check = useConnectionCheck(name, level, false);
  const result = check.data;
  // A test the server refused (no organization open, no right to it) says why, as a check that ran says what failed.
  const reason = check.isError ? apiErrorMessage(check.error, "Connection failed") : (result?.reason ?? "Connection failed");
  return (
    <span className="inline-flex items-center gap-2">
      {(result || check.isError) &&
        !check.isFetching &&
        (result?.status === "UP" && !check.isError ? (
          <span className="inline-flex items-center gap-1 text-[10px] px-1.5 py-0.5 rounded bg-green-100 text-green-700">
            <CheckCircle className="w-3 h-3" /> connection OK
          </span>
        ) : (
          <Tooltip content={<span className="whitespace-pre-line">{reason}</span>}>
            <span className="inline-flex items-center gap-1 text-[10px] px-1.5 py-0.5 rounded bg-red-100 text-red-700 cursor-help">
              <XCircle className="w-3 h-3" /> connection failed
            </span>
          </Tooltip>
        ))}
      <ConnectionTestButton testing={check.isFetching} onTest={() => void check.refetch()} label={label} />
    </span>
  );
}
