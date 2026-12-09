import { useState } from "react";
import { useNavigate } from "react-router-dom";
import type { AdminOrganizationDetail } from "./api";
import { DeleteOrganizationDialog } from "./DeleteOrganizationDialog";
import { LocalSessionsDialog, ResumeDialog, SuspendDialog } from "./OrganizationDialogs";
import { ADMIN_ROUTES } from "@/shared/routes";

const plain =
  "inline-flex h-9 items-center rounded-lg border border-gray-300 bg-surface px-3.5 text-sm font-medium text-gray-700 hover:bg-gray-50";
const danger = "inline-flex h-9 items-center rounded-lg border border-red-300 bg-surface px-3.5 text-sm font-medium text-red-700 hover:bg-red-50";

/**
 * AdminOrg's actions on the organization, each through its dialog: Suspend or Resume — a closed one is neither — local
 * sessions on or off, and Delete organization for one that is closed or suspended. Once deleted, the page leaves for the list.
 */
export function OrganizationActions({ organization }: { organization: AdminOrganizationDetail }) {
  const navigate = useNavigate();
  const [suspending, setSuspending] = useState(false);
  const [resuming, setResuming] = useState(false);
  const [togglingLocal, setTogglingLocal] = useState(false);
  const [deleting, setDeleting] = useState(false);
  const closed = organization.status === "ARCHIVED";
  const deletable = closed || organization.status === "SUSPENDED";

  return (
    <div className="flex w-full flex-wrap items-center gap-2 tablet:w-auto [&>button]:h-11 [&>button]:flex-1 tablet:[&>button]:h-9 tablet:[&>button]:flex-none">
      {organization.status === "SUSPENDED" && (
        <button type="button" onClick={() => setResuming(true)} className={plain}>
          Resume
        </button>
      )}
      {!deletable && (
        <button type="button" onClick={() => setSuspending(true)} className={plain}>
          Suspend
        </button>
      )}
      {!closed && (
        <button type="button" onClick={() => setTogglingLocal(true)} className={plain}>
          {organization.localSessions ? "Turn off local sessions" : "Turn on local sessions"}
        </button>
      )}
      {deletable && (
        <button type="button" onClick={() => setDeleting(true)} className={danger}>
          Delete organization…
        </button>
      )}

      {suspending && <SuspendDialog organization={organization} onClose={() => setSuspending(false)} />}
      {resuming && <ResumeDialog organization={organization} onClose={() => setResuming(false)} />}
      {togglingLocal && <LocalSessionsDialog organization={organization} onClose={() => setTogglingLocal(false)} />}
      {deleting && (
        <DeleteOrganizationDialog
          orgId={organization.id}
          name={organization.name}
          onClose={() => setDeleting(false)}
          onDeleted={() => navigate(ADMIN_ROUTES.organizations, { replace: true })}
        />
      )}
    </div>
  );
}
