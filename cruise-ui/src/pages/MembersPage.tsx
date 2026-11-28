import { useEffect, useRef, useState } from "react";
import axios from "axios";
import { ChevronRight, Search, UserPlus, UsersRound } from "lucide-react";
import { useLocation, useNavigate, useSearchParams } from "react-router-dom";
import type { Member, OrgProject } from "@/features/members/api";
import { useMembers } from "@/features/members/hooks";
import { useInvitationsAvailable } from "@/features/organization/hooks";
import { MemberPanel } from "@/features/members/MemberPanel";
import { displayName, initials, matches, reachLine } from "@/features/members/people";
import { InviteDialog } from "@/features/invitations/InviteDialog";
import type { InviteFormInitial } from "@/features/invitations/InviteForm";
import { InvitationsTab } from "@/features/invitations/InvitationsTab";
import { useInvitations } from "@/features/invitations/hooks";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { useAuth } from "@/shared/hooks/useAuth";
import { useToast } from "@/shared/hooks/useToast";
import { Skeleton } from "@/shared/ui/Skeleton";
import { cn } from "@/shared/ui/utils";

type Tab = "people" | "invitations";

const FROM_LIST = { fromPeopleList: true } as const;

/** The tab panel's width (48rem) from which the list and the person sit side by side — the `@3xl` of its classes. */
const SIDE_BY_SIDE = 768;

/**
 * Members (Members): the organization's people on the left, searchable by name or email; picking one opens their panel
 * on the right. Where the page is narrower than 48rem (a phone, an upright tablet) it is one or the other: the list, or the
 * person with a way back. The person picked is in the address (`?person=`), so the browser's Back returns to the list. An
 * Invitations tab sits beside it (open and declined invitations, each with its own actions). Its managers only
 * — the API answers anyone else 403, a platform admin who does not manage it included.
 */
export function MembersPage() {
  const isManager = useAuth((s) => s.hasRole("MANAGER"));
  const { data, isLoading, error, refetch } = useMembers(isManager);
  const invitesAvailable = useInvitationsAvailable();
  const invitations = useInvitations(isManager && invitesAvailable);
  const [query, setQuery] = useState("");
  const [tab, setTab] = useState<Tab>("people");
  const [inviteDialog, setInviteDialog] = useState<{ key: string; initial?: InviteFormInitial } | null>(null);
  const [searchParams, setSearchParams] = useSearchParams();
  const location = useLocation();
  const navigate = useNavigate();
  const selectedId = searchParams.get("person");
  const panes = useRef<HTMLDivElement>(null);
  // Where the list was scrolled to, and whose row was picked: one pane at a time, the list comes back as it was left.
  const listScroll = useRef(0);
  const pickedFrom = useRef<string | null>(null);
  const select = (userId: string | null, replace = false) => {
    if (userId) {
      listScroll.current = document.querySelector("main")?.scrollTop ?? 0;
      pickedFrom.current = userId;
    }
    setSearchParams(
      (prev) => {
        const next = new URLSearchParams(prev);
        if (userId) next.set("person", userId);
        else next.delete("person");
        return next;
      },
      // A person opened from the list says so: All people then goes Back instead of piling up another list entry.
      { replace, state: userId ? FROM_LIST : undefined },
    );
  };
  const back = () => {
    if ((location.state as typeof FROM_LIST | null)?.fromPeopleList) navigate(-1);
    else select(null, true);
  };
  const refused = !isManager || (axios.isAxiosError(error) && error.response?.status === 403);

  // `/org/members?invite=1` opens Invite straight away (the checklist's "Invite your team" action).
  useEffect(() => {
    if (searchParams.get("invite") === "1") {
      setInviteDialog({ key: "query" });
      setSearchParams(
        (prev) => {
          prev.delete("invite");
          return prev;
        },
        { replace: true },
      );
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  useEffect(() => {
    if (error && !refused) {
      useToast.getState().add({ type: "error", title: "Could not load members", message: apiErrorMessage(error, "The members did not load.") });
    }
  }, [error, refused]);

  const members = data?.members ?? [];
  const shown = members.filter((member) => matches(member, query));
  const selected = members.find((member) => member.userId === selectedId) ?? null;
  // One pane at a time below 48rem: the person when one is picked (and found), else the list.
  const showingPerson = selected !== null && !!data;

  // One pane at a time, the other pane is another screen: the person opens at its top with the way back focused; the list
  // comes back where it was, the row that was picked focused. Side by side, nothing moves.
  const screen = showingPerson ? `person:${selectedId}` : "list";
  const shownScreen = useRef(screen);
  useEffect(() => {
    if (shownScreen.current === screen) return;
    shownScreen.current = screen;
    if ((panes.current?.clientWidth ?? 0) >= SIDE_BY_SIDE) return;
    const main = document.querySelector("main");
    if (showingPerson) {
      main?.scrollTo({ top: 0 });
      document.getElementById("member-panel-back")?.focus({ preventScroll: true });
    } else {
      main?.scrollTo({ top: listScroll.current });
      if (pickedFrom.current) document.getElementById(`person-row-${pickedFrom.current}`)?.focus({ preventScroll: true });
    }
  }, [screen, showingPerson]);

  return (
    <div className="max-w-6xl space-y-6">
      <div className="flex flex-wrap items-start justify-between gap-4">
        <div className="min-w-0">
          <h1 className="text-2xl font-bold text-gray-900">Members</h1>
          <p className="mt-1 text-sm text-gray-600">Pick a person to change their organization role and project access.</p>
        </div>
        {!refused && data && invitesAvailable && (
          <button
            type="button"
            onClick={() => setInviteDialog({ key: "new" })}
            className="inline-flex h-11 tablet:h-10 items-center gap-2 rounded-lg bg-blue-600 px-4 text-sm font-medium text-white hover:bg-blue-700 dark:hover:bg-blue-500"
          >
            <UserPlus className="h-4 w-4" aria-hidden="true" />
            <span className="hidden tablet:inline">Invite people</span>
            <span className="tablet:hidden">Invite</span>
          </button>
        )}
      </div>

      {refused ? (
        <p className="text-sm text-gray-600">Only the organization's managers see this page.</p>
      ) : (
        <>
          <div role="tablist" aria-label="Members" className="flex gap-1 border-b border-gray-200">
            <button
              type="button"
              role="tab"
              aria-selected={tab === "people"}
              onClick={() => setTab("people")}
              className={cn(
                "-mb-px border-b-2 px-4 py-2 text-sm font-medium",
                tab === "people" ? "border-blue-600 text-blue-700" : "border-transparent text-gray-600 hover:text-gray-900",
              )}
            >
              People ({members.length})
            </button>
            {invitesAvailable && (
              <button
                type="button"
                role="tab"
                aria-selected={tab === "invitations"}
                onClick={() => setTab("invitations")}
                className={cn(
                  "-mb-px border-b-2 px-4 py-2 text-sm font-medium",
                  tab === "invitations" ? "border-blue-600 text-blue-700" : "border-transparent text-gray-600 hover:text-gray-900",
                )}
              >
                Invitations ({invitations.data?.openCount ?? 0})
              </button>
            )}
          </div>

          {tab === "people" ? (
            // The list scrolls inside a window-high column, so a long organization does not push the page far below an
            // empty panel; the panel stretches to the list's height.
            <div ref={panes} role="tabpanel" className="@container">
              <div className="flex items-stretch gap-6">
                <section
                  aria-label="People"
                  className={cn(
                    "min-h-64 w-full min-w-0 flex-col overflow-hidden rounded-xl border border-gray-200 bg-surface @3xl:flex @3xl:max-h-[calc(100dvh-13rem)] @3xl:w-auto @3xl:flex-[1_1_280px]",
                    showingPerson ? "hidden" : "flex",
                  )}
                >
                  <div className="shrink-0 border-b border-gray-200 p-3">
                    <label className="relative flex items-center">
                      <Search className="pointer-events-none absolute left-3 h-4 w-4 text-gray-500" aria-hidden="true" />
                      <input
                        type="search"
                        aria-label="Find a person"
                        placeholder="Find a person"
                        value={query}
                        onChange={(e) => setQuery(e.target.value)}
                        className="input h-11 pl-9 tablet:h-10"
                      />
                    </label>
                  </div>
                  {isLoading ? (
                    <ListSkeleton />
                  ) : error ? (
                    <p className="p-6 text-center text-sm text-gray-600">
                      Could not load members —{" "}
                      <button type="button" onClick={() => refetch()} className="font-medium text-blue-700 hover:text-blue-900">
                        retry
                      </button>
                    </p>
                  ) : shown.length === 0 ? (
                    <p className="p-6 text-center text-sm text-gray-500">No one matches</p>
                  ) : (
                    <ul className="flex min-h-0 flex-1 flex-col gap-0.5 overflow-y-auto p-2">
                      {shown.map((member) => (
                        <li key={member.userId}>
                          <PersonRow member={member} projects={data?.projects ?? []} selected={member.userId === selectedId} onSelect={() => select(member.userId)} />
                        </li>
                      ))}
                    </ul>
                  )}
                </section>
                <section
                  aria-label="Person"
                  className={cn("min-w-0 flex-[999_1_420px] rounded-xl border border-gray-200 bg-surface @3xl:block", showingPerson ? "block" : "hidden")}
                >
                  {selected && data ? (
                    <MemberPanel
                      key={selected.userId}
                      member={selected}
                      projects={data.projects}
                      onDeleted={() => select(null, true)}
                      onBack={back}
                    />
                  ) : (
                    <div className="flex h-full min-h-64 flex-col items-center justify-center gap-3 p-6 text-center">
                      <UsersRound className="h-8 w-8 text-gray-300" aria-hidden="true" />
                      <p className="max-w-xs text-sm text-gray-500">Pick a person to see their organization role and project access.</p>
                    </div>
                  )}
                </section>
              </div>
            </div>
          ) : (
            <div role="tabpanel" className="rounded-xl border border-gray-200 bg-surface">
              {data && <InvitationsTab projects={data.projects} onInviteAgain={(initial) => setInviteDialog({ key: initial.email, initial })} />}
            </div>
          )}
        </>
      )}

      {inviteDialog && data && (
        <InviteDialog
          key={inviteDialog.key}
          projects={data.projects}
          initial={inviteDialog.initial}
          onClose={() => setInviteDialog(null)}
          onSent={() => setTab("invitations")}
        />
      )}
    </div>
  );
}

/** A person in the list: initials, name (else email), what they reach, and the Manager chip. */
function PersonRow({ member, projects, selected, onSelect }: { member: Member; projects: OrgProject[]; selected: boolean; onSelect: () => void }) {
  return (
    <button
      id={`person-row-${member.userId}`}
      type="button"
      aria-current={selected ? "true" : undefined}
      onClick={onSelect}
      className={cn("flex min-h-12 w-full items-center gap-3 rounded-lg px-3 py-2.5 text-left", selected ? "bg-blue-50" : "hover:bg-gray-50")}
    >
      <span
        aria-hidden="true"
        className={cn(
          "grid h-8 w-8 shrink-0 place-items-center rounded-full text-xs font-semibold",
          selected ? "bg-blue-100 text-blue-700" : "bg-gray-100 text-gray-700",
        )}
      >
        {initials(member)}
      </span>
      <span className="min-w-0 flex-1">
        <span
          className={cn(
            "block truncate text-sm",
            selected ? "font-semibold text-blue-700" : member.enabled ? "font-medium text-gray-900" : "font-medium text-gray-600",
          )}
        >
          {displayName(member)}
        </span>
        <span className="block truncate text-xs text-gray-600">{reachLine(member, projects)}</span>
      </span>
      {member.orgRole === "MANAGER" && (
        <span className="shrink-0 rounded-md bg-blue-100 px-2 text-xs font-semibold leading-5 text-blue-800">Manager</span>
      )}
      {/* Narrow, a row opens the person's screen; wide, the chevron marks the one shown beside the list. */}
      <ChevronRight className={cn("h-4 w-4 shrink-0", selected ? "text-blue-700" : "text-gray-400 @3xl:hidden")} aria-hidden="true" />
    </button>
  );
}

function ListSkeleton() {
  return (
    <div className="flex flex-col gap-3 p-4" aria-busy="true">
      {Array.from({ length: 5 }).map((_, i) => (
        <div key={i} className="flex items-center gap-3">
          <Skeleton className="h-8 w-8 rounded-full" />
          <div className="flex-1 space-y-1.5">
            <Skeleton className="h-3.5 w-32" />
            <Skeleton className="h-3 w-20" />
          </div>
        </div>
      ))}
    </div>
  );
}
