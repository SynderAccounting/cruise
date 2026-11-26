import { useState } from "react";
import type { OrganizationStatus } from "./api";
import { useResumeOrganization, useSetLocalSessions, useSuspendOrganization } from "./hooks";
import { DialogActions } from "@/shared/ui/ResponsiveDialog";
import { Dialog } from "./Dialog";
import { formatDate } from "./format";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { cn } from "@/shared/ui/utils";

/** What the three dialogs below change: the list row and the detail page both have these fields. */
export interface OrganizationActionTarget {
  id: string;
  name: string;
  localSessions: boolean;
}

/** What `StatusBadge` reads: again, both the list row and the detail page have it. */
export interface OrganizationStatusInfo {
  status: OrganizationStatus;
  statusReason: string | null;
  statusChangedAt: string | null;
}

export function StatusBadge({ row }: { row: OrganizationStatusInfo }) {
  const styles: Record<OrganizationStatus, string> = {
    ACTIVE: "bg-emerald-50 text-emerald-700",
    SUSPENDED: "bg-red-50 text-red-700",
    PENDING: "bg-amber-50 text-amber-800",
    ARCHIVED: "bg-gray-100 text-gray-600",
  };
  const label = row.status.charAt(0) + row.status.slice(1).toLowerCase();
  return (
    <div>
      <span className={cn("inline-flex rounded-full px-2 py-0.5 text-xs font-semibold", styles[row.status])}>{label}</span>
      {row.statusChangedAt && <p className="mt-1 text-xs text-gray-500">{formatDate(row.statusChangedAt)}</p>}
      {row.status === "SUSPENDED" && row.statusReason && <p className="mt-0.5 max-w-[220px] text-xs text-gray-600">{row.statusReason}</p>}
    </div>
  );
}

/** A compact on/off switch, no label of its own — the column header or the Sessions section already says what it toggles. */
export function LocalSessionsSwitch({ row, onToggle }: { row: OrganizationActionTarget; onToggle: () => void }) {
  return (
    <button
      type="button"
      role="switch"
      aria-checked={row.localSessions}
      aria-label={`Local sessions for ${row.name}`}
      onClick={onToggle}
      className={cn("relative inline-flex h-5 w-9 items-center rounded-full transition-colors", row.localSessions ? "bg-blue-600" : "bg-gray-200")}
    >
      <span className={cn("inline-block h-3.5 w-3.5 transform rounded-full bg-white transition-transform", row.localSessions ? "translate-x-4.5" : "translate-x-1")} />
    </button>
  );
}

export function SuspendDialog({ organization, onClose }: { organization: OrganizationActionTarget; onClose: () => void }) {
  const suspend = useSuspendOrganization();
  const [reason, setReason] = useState("");
  const [error, setError] = useState<string | null>(null);

  const submit = (event: React.FormEvent) => {
    event.preventDefault();
    setError(null);
    const trimmed = reason.trim();
    if (!trimmed) {
      setError("A reason is required.");
      return;
    }
    suspend.mutate(
      { id: organization.id, reason: trimmed },
      { onSuccess: onClose, onError: (err) => setError(apiErrorMessage(err, `${organization.name} was not suspended.`)) },
    );
  };

  return (
    <Dialog title={`Suspend ${organization.name}?`} onClose={onClose}>
      <form onSubmit={submit} className="space-y-4">
        <p className="text-sm text-gray-700">
          Its people see only a "suspended" page; its jobs and agents stop; running sessions are stopped.
        </p>
        <label className="block">
          <span className="mb-1 block text-sm font-medium text-gray-700">Reason</span>
          <textarea
            value={reason}
            maxLength={500}
            rows={3}
            autoFocus
            required
            onChange={(e) => setReason(e.target.value)}
            className="input"
          />
          <span className="mt-1 block text-right text-xs text-gray-400">{reason.length}/500</span>
        </label>
        {error && <p className="whitespace-pre-line text-sm text-red-700">{error}</p>}
        <DialogActions>
          <button type="button" onClick={onClose} className="rounded-lg bg-gray-100 px-4 py-2 text-sm font-medium text-gray-700 hover:bg-gray-200">
            Cancel
          </button>
          <button
            type="submit"
            disabled={suspend.isPending || !reason.trim()}
            className="rounded-lg bg-red-600 px-4 py-2 text-sm font-medium text-white hover:bg-red-700 dark:hover:bg-red-500 disabled:opacity-50"
          >
            {suspend.isPending ? "Suspending…" : "Suspend"}
          </button>
        </DialogActions>
      </form>
    </Dialog>
  );
}

export function ResumeDialog({ organization, onClose }: { organization: OrganizationActionTarget; onClose: () => void }) {
  const resume = useResumeOrganization();
  const [error, setError] = useState<string | null>(null);

  const submit = () => {
    setError(null);
    resume.mutate(organization.id, { onSuccess: onClose, onError: (err) => setError(apiErrorMessage(err, `${organization.name} was not resumed.`)) });
  };

  return (
    <Dialog title={`Resume ${organization.name}?`} onClose={onClose}>
      <p className="text-sm text-gray-700">Its people, jobs and agents work again. Its suspension reason is cleared.</p>
      {error && <p className="whitespace-pre-line text-sm text-red-700">{error}</p>}
      <DialogActions>
        <button type="button" onClick={onClose} className="rounded-lg bg-gray-100 px-4 py-2 text-sm font-medium text-gray-700 hover:bg-gray-200">
          Cancel
        </button>
        <button
          type="button"
          onClick={submit}
          disabled={resume.isPending}
          className="rounded-lg bg-blue-600 px-4 py-2 text-sm font-medium text-white hover:bg-blue-700 dark:hover:bg-blue-500 disabled:opacity-50"
        >
          {resume.isPending ? "Resuming…" : "Resume"}
        </button>
      </DialogActions>
    </Dialog>
  );
}

export function LocalSessionsDialog({ organization, onClose }: { organization: OrganizationActionTarget; onClose: () => void }) {
  const setLocal = useSetLocalSessions();
  const [error, setError] = useState<string | null>(null);
  const turningOn = !organization.localSessions;

  const submit = () => {
    setError(null);
    setLocal.mutate(
      { id: organization.id, enabled: turningOn },
      { onSuccess: onClose, onError: (err) => setError(apiErrorMessage(err, `${organization.name}'s local sessions were not changed.`)) },
    );
  };

  return (
    <Dialog title={turningOn ? `Turn on local sessions for ${organization.name}?` : `Turn off local sessions for ${organization.name}?`} onClose={onClose}>
      {turningOn ? (
        <p className="text-sm text-gray-700">
          Agent sessions of {organization.name} will run on this server — for organizations you trust. A session gets its organization's
          own Claude subscription and none of the portal's keys. Without the session sandbox (Platform settings → Execution &amp; paths) it
          reads and writes whatever the portal's user can: every project's repositories, other sessions' files and processes. With the
          sandbox on, it sees its own project alone.
        </p>
      ) : (
        <p className="text-sm text-gray-700">Sessions running now finish; new ones are refused.</p>
      )}
      {error && <p className="whitespace-pre-line text-sm text-red-700">{error}</p>}
      <DialogActions>
        <button type="button" onClick={onClose} className="rounded-lg bg-gray-100 px-4 py-2 text-sm font-medium text-gray-700 hover:bg-gray-200">
          Cancel
        </button>
        <button
          type="button"
          onClick={submit}
          disabled={setLocal.isPending}
          className="rounded-lg bg-blue-600 px-4 py-2 text-sm font-medium text-white hover:bg-blue-700 dark:hover:bg-blue-500 disabled:opacity-50"
        >
          {setLocal.isPending ? "Saving…" : turningOn ? "Turn on" : "Turn off"}
        </button>
      </DialogActions>
    </Dialog>
  );
}
