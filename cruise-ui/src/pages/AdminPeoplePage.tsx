import { useEffect, useRef, useState } from "react";
import { useSearchParams } from "react-router-dom";
import { MoreVertical } from "lucide-react";
import { organizationsOf, type AdminPerson } from "@/features/admin/api";
import { useAdminPeople } from "@/features/admin/hooks";
import { PersonActionDialog, type PersonActionKind } from "@/features/admin/PersonActionDialog";
import { relativeTime } from "@/features/admin/format";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { Pagination } from "@/shared/ui/Pagination";
import { TableSkeleton } from "@/shared/ui/Skeleton";
import { cn } from "@/shared/ui/utils";

/** How long a keystroke in search waits before it becomes a request. */
const SEARCH_DEBOUNCE_MS = 300;

/**
 * AdminPeople (`/admin/people`): every account on Cruise, across every organization — server-paged and
 * filtered. [org] deep-links from AdminOrg's "See in People" (`?org={id}`); the rest of the filters are local to this
 * visit.
 */
export function AdminPeoplePage() {
  const [params, setParams] = useSearchParams();
  const org = params.get("org") ?? "";
  const [qInput, setQInput] = useState("");
  const [q, setQ] = useState("");
  const searchTimer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const [adminsOnly, setAdminsOnly] = useState(false);
  const [disabledOnly, setDisabledOnly] = useState(false);
  const [page, setPage] = useState(0);
  const [pageSize, setPageSize] = useState(50);
  const { data, isLoading, isFetching, error, refetch } = useAdminPeople({
    q: q.trim() || undefined,
    org: org || undefined,
    admins: adminsOnly || undefined,
    disabled: disabledOnly || undefined,
    page,
    size: pageSize,
  });
  const [action, setAction] = useState<{ person: AdminPerson; kind: PersonActionKind } | null>(null);

  useEffect(() => () => {
    if (searchTimer.current) clearTimeout(searchTimer.current);
  }, []);

  // The pager would otherwise strand the admin on a page that just lost its last row — deleting the only account of
  // the last page, say. Stepping back a page re-requests it rather than showing an empty table with no way out.
  useEffect(() => {
    if (data && data.items.length === 0 && page > 0) setPage(page - 1);
  }, [data, page]);

  const search = (value: string) => {
    setQInput(value);
    if (searchTimer.current) clearTimeout(searchTimer.current);
    searchTimer.current = setTimeout(() => {
      setQ(value);
      setPage(0);
    }, SEARCH_DEBOUNCE_MS);
  };

  const setOrg = (value: string) => {
    setPage(0);
    const next = new URLSearchParams(params);
    if (value) next.set("org", value);
    else next.delete("org");
    setParams(next, { replace: true });
  };

  return (
    // Laid out by the page's own width: cards below 48rem, the table from it, Platform role and Last active as columns from 64rem.
    <div className="@container space-y-6">
      <div>
        <h2 className="text-[22px] font-bold leading-7 text-gray-900 tablet:text-2xl">People</h2>
        <p className="mt-1 text-sm text-gray-600">Every account on Cruise, across all organizations.</p>
      </div>

      <div className="flex flex-wrap items-center gap-x-3 gap-y-2.5">
        <input
          type="search"
          aria-label="Search by name or email"
          placeholder="Search by name or email..."
          value={qInput}
          onChange={(e) => search(e.target.value)}
          className="input h-11 w-full tablet:h-auto tablet:max-w-xs"
        />
        <select
          aria-label="Organization"
          value={org}
          onChange={(e) => setOrg(e.target.value)}
          className="input h-11 w-full tablet:h-auto tablet:max-w-xs"
        >
          <option value="">All organizations</option>
          <option value="none">No organization</option>
          {(data?.organizations ?? []).map((o) => (
            <option key={o.id} value={o.id}>
              {o.name}
            </option>
          ))}
        </select>
        <label className="inline-flex min-h-11 items-center gap-2 text-sm text-gray-700 tablet:min-h-0">
          <input
            type="checkbox"
            checked={adminsOnly}
            onChange={(e) => {
              setAdminsOnly(e.target.checked);
              setPage(0);
            }}
          />
          Platform admins only
        </label>
        <label className="inline-flex min-h-11 items-center gap-2 text-sm text-gray-700 tablet:min-h-0">
          <input
            type="checkbox"
            checked={disabledOnly}
            onChange={(e) => {
              setDisabledOnly(e.target.checked);
              setPage(0);
            }}
          />
          Disabled only
        </label>
      </div>

      {error && !data ? (
        <p className="rounded-xl border border-gray-200 bg-surface p-6 text-center text-sm text-gray-600">
          {apiErrorMessage(error, "Could not load people.")}{" "}
          <button type="button" onClick={() => void refetch()} className="font-medium text-blue-700 hover:text-blue-900">
            retry
          </button>
        </p>
      ) : isLoading || !data ? (
        <TableSkeleton rows={6} cols={6} />
      ) : data.items.length === 0 ? (
        <p className="rounded-xl border border-dashed border-gray-300 bg-surface p-6 text-center text-sm text-gray-600">No accounts match.</p>
      ) : (
        <>
          {/* Cards, below 48rem. */}
          <ul className={cn("flex flex-col gap-2.5 @[48rem]:hidden", isFetching && "opacity-60 transition-opacity")}>
            {data.items.map((person) => (
              <li key={person.id}>
                <PersonCard person={person} onAction={(kind) => setAction({ person, kind })} />
              </li>
            ))}
          </ul>
          <div className={cn("hidden rounded-xl border border-gray-200 bg-surface @[48rem]:block", isFetching && "opacity-60 transition-opacity")}>
            <table className="w-full table-fixed border-collapse text-sm">
              <caption className="sr-only">People on Cruise</caption>
              <thead>
                <tr className="bg-gray-50 text-left text-[13px] font-medium text-gray-600">
                  <th scope="col" className="py-3 pl-5 pr-3 font-medium">Name</th>
                  <th scope="col" className="w-[24%] p-3 font-medium">Organization</th>
                  <th scope="col" className="hidden w-[7rem] p-3 font-medium @[64rem]:table-cell">Platform role</th>
                  <th scope="col" className="w-[6.5rem] p-3 font-medium">Status</th>
                  <th scope="col" className="hidden w-[7.5rem] p-3 font-medium @[64rem]:table-cell">Last active</th>
                  <th scope="col" className="w-[13rem] py-3 pl-3 pr-5 text-right font-medium @[64rem]:w-[19.5rem]">
                    <span className="sr-only">Actions</span>
                  </th>
                </tr>
              </thead>
              <tbody>
                {data.items.map((person) => (
                  <PersonRow key={person.id} person={person} onAction={(kind) => setAction({ person, kind })} />
                ))}
              </tbody>
            </table>
          </div>
          <Pagination page={page} pageSize={pageSize} totalItems={data.total} onPageChange={setPage} onPageSizeChange={setPageSize} />
        </>
      )}

      {action && <PersonActionDialog person={action.person} kind={action.kind} onClose={() => setAction(null)} />}
    </div>
  );
}

function PersonRow({ person, onAction }: { person: AdminPerson; onAction: (kind: PersonActionKind) => void }) {
  return (
    <tr className="border-t border-gray-100 align-top">
      <td className="py-3 pl-5 pr-3">
        <PersonName person={person} />
        {/* Platform role and Last active, under the name until they have columns of their own. */}
        <p className="mt-0.5 text-xs text-gray-500 @[64rem]:hidden">
          {person.platformAdmin ? "Platform admin · " : ""}
          {person.demo ? "Demo account · " : ""}Last active {relativeTime(person.lastSeenAt)}
        </p>
      </td>
      <td className="p-3">
        {organizationsOf(person).length > 0 ? (
          <OrganizationChips person={person} />
        ) : (
          <div>
            <span className="text-gray-500">No organization</span>
            {person.invitationPending && <p className="text-xs text-gray-500">Invitation pending</p>}
          </div>
        )}
      </td>
      <td className="hidden p-3 text-gray-700 @[64rem]:table-cell">{person.platformAdmin ? "Admin" : person.demo ? "Demo" : "—"}</td>
      <td className="p-3">
        <span className={cn("text-sm", person.enabled ? "text-gray-700" : "text-red-700")}>{person.enabled ? "Enabled" : "Disabled"}</span>
      </td>
      <td className="hidden whitespace-nowrap p-3 text-gray-600 @[64rem]:table-cell">{relativeTime(person.lastSeenAt)}</td>
      <td className="py-2.5 pl-3 pr-5 text-right">
        <div className="inline-flex flex-wrap items-center justify-end gap-2">
          <PersonActions person={person} onAction={onAction} />
        </div>
      </td>
    </tr>
  );
}

/** The person's name — the address when there is none — with You, Google or Unverified beside it, and the address under it. */
function PersonName({ person }: { person: AdminPerson }) {
  return (
    <>
      <div className="flex flex-wrap items-center gap-1.5">
        <span className="font-semibold text-gray-900 [overflow-wrap:anywhere]">{person.name || person.email}</span>
        {person.self && <span className="rounded-full bg-blue-50 px-1.5 py-0.5 text-[11px] font-semibold text-blue-700">You</span>}
        {person.provider === "GOOGLE" ? (
          <span className="rounded-full bg-gray-100 px-1.5 py-0.5 text-[11px] font-semibold text-gray-600">Google</span>
        ) : (
          !person.verified && <span className="rounded-full bg-amber-50 px-1.5 py-0.5 text-[11px] font-semibold text-amber-800">Unverified</span>
        )}
      </div>
      {person.name && <p className="text-xs text-gray-500 [overflow-wrap:anywhere]">{person.email}</p>}
    </>
  );
}

/** A person on a phone or an upright tablet: name, organization, role, status and when last seen, then the buttons. */
function PersonCard({ person, onAction }: { person: AdminPerson; onAction: (kind: PersonActionKind) => void }) {
  return (
    <article className="flex flex-col gap-2.5 rounded-xl border border-gray-200 bg-surface p-4">
      <div>
        <PersonName person={person} />
      </div>
      <p className="text-[13px] text-gray-700">
        <PersonOrganization person={person} />
      </p>
      <p className="text-xs text-gray-500">
        {person.platformAdmin && <span className="font-semibold text-gray-700">Platform admin · </span>}
        {person.demo && <span className="font-semibold text-gray-700">Demo account · </span>}
        <span className={person.enabled ? "" : "font-semibold text-red-700"}>{person.enabled ? "Enabled" : "Disabled"}</span>
        <span> · Last active {relativeTime(person.lastSeenAt)}</span>
      </p>
      <div className="flex flex-wrap items-center gap-2 border-t border-gray-100 pt-3 [&>button:not([aria-haspopup])]:h-11 [&>button:not([aria-haspopup])]:flex-1">
        <PersonActions person={person} onAction={onAction} large />
      </div>
    </article>
  );
}

function PersonOrganization({ person }: { person: AdminPerson }) {
  if (organizationsOf(person).length === 0) {
    return (
      <>
        <span className="text-gray-500">No organization</span>
        {person.invitationPending && <span className="text-xs text-gray-500"> · invitation pending</span>}
      </>
    );
  }
  return <OrganizationChips person={person} />;
}

/** A chip per organization the person belongs to: its name, Manager where they run it, and its status unless active. */
function OrganizationChips({ person }: { person: AdminPerson }) {
  return (
    <ul className="flex flex-wrap gap-1.5" aria-label="Organizations">
      {organizationsOf(person).map((organization) => (
        <li key={organization.id} className="inline-flex max-w-full items-center gap-1 rounded-full border border-gray-200 bg-gray-50 px-2 py-0.5 text-xs">
          <span className="truncate text-gray-900">{organization.name}</span>
          {organization.manager && <span className="shrink-0 font-semibold text-gray-600">· Manager</span>}
          {organization.status !== "ACTIVE" && (
            <span className="shrink-0 text-gray-500">· {organization.status.charAt(0) + organization.status.slice(1).toLowerCase()}</span>
          )}
        </li>
      ))}
    </ul>
  );
}

/**
 * The buttons a person's row offers: Disable or Enable, Make or Remove platform admin, Make demo account or take it off, and
 * More with Delete account.
 */
function PersonActions({ person, onAction, large = false }: { person: AdminPerson; onAction: (kind: PersonActionKind) => void; large?: boolean }) {
  return (
    <>
      {person.enabled
        ? person.can.disable && (
            <button type="button" onClick={() => onAction("disable")} className="h-8 rounded-lg border border-gray-300 bg-surface px-2.5 text-[13px] font-medium text-gray-700 hover:bg-gray-50">
              Disable
            </button>
          )
        : person.can.enable && (
            <button type="button" onClick={() => onAction("enable")} className="h-8 rounded-lg border border-gray-300 bg-surface px-2.5 text-[13px] font-medium text-gray-700 hover:bg-gray-50">
              Enable
            </button>
          )}
      {person.platformAdmin ? (
        person.can.removeAdmin ? (
          <button type="button" onClick={() => onAction("removeAdmin")} className="h-8 rounded-lg border border-gray-300 bg-surface px-2.5 text-[13px] font-medium text-gray-700 hover:bg-gray-50">
            Remove platform admin
          </button>
        ) : (
          <button
            type="button"
            disabled
            title={person.blocked.removeAdmin ?? "The last platform admin can't be removed."}
            className="h-8 cursor-not-allowed rounded-lg border border-gray-200 bg-surface px-2.5 text-[13px] font-medium text-gray-400"
          >
            Remove platform admin
          </button>
        )
      ) : (
        person.can.makeAdmin && (
          <button type="button" onClick={() => onAction("makeAdmin")} className="h-8 rounded-lg border border-gray-300 bg-surface px-2.5 text-[13px] font-medium text-gray-700 hover:bg-gray-50">
            Make platform admin
          </button>
        )
      )}
      {person.can.makeDemo && (
        <button type="button" onClick={() => onAction("makeDemo")} className="h-8 rounded-lg border border-gray-300 bg-surface px-2.5 text-[13px] font-medium text-gray-700 hover:bg-gray-50">
          Make demo account
        </button>
      )}
      {person.can.removeDemo && (
        <button type="button" onClick={() => onAction("removeDemo")} className="h-8 rounded-lg border border-gray-300 bg-surface px-2.5 text-[13px] font-medium text-gray-700 hover:bg-gray-50">
          Take demo account off
        </button>
      )}
      {person.can.delete && <MoreMenu onDelete={() => onAction("delete")} large={large} />}
    </>
  );
}

/** The row's "More" menu — Delete account only, in red, as the mock draws it. */
function MoreMenu({ onDelete, large = false }: { onDelete: () => void; large?: boolean }) {
  const [open, setOpen] = useState(false);
  const rootRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    if (!open) return;
    const away = (event: MouseEvent) => {
      if (!rootRef.current?.contains(event.target as Node)) setOpen(false);
    };
    document.addEventListener("mousedown", away);
    return () => document.removeEventListener("mousedown", away);
  }, [open]);

  return (
    <div ref={rootRef} className="relative">
      <button
        type="button"
        onClick={() => setOpen((o) => !o)}
        aria-haspopup="menu"
        aria-expanded={open}
        aria-label="More actions"
        className={cn("grid place-items-center rounded-lg border border-gray-300 bg-surface text-gray-500 hover:bg-gray-50", large ? "h-11 w-11" : "h-8 w-8")}
      >
        <MoreVertical className="h-4 w-4" />
      </button>
      {open && (
        <div role="menu" className={cn("absolute right-0 z-10 w-44 rounded-lg border border-gray-200 bg-surface py-1 shadow-lg", large ? "bottom-12" : "top-9")}>
          <button
            type="button"
            role="menuitem"
            onClick={() => {
              setOpen(false);
              onDelete();
            }}
            className={cn("block w-full px-3 text-left text-sm font-medium text-red-700 hover:bg-red-50", large ? "py-3" : "py-2")}
          >
            Delete account
          </button>
        </div>
      )}
    </div>
  );
}
