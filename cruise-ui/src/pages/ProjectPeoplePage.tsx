import { useState } from "react";
import axios from "axios";
import { Search, UserPlus } from "lucide-react";
import { useQueryClient } from "@tanstack/react-query";
import { MEMBERS_KEY } from "@/features/members/hooks";
import type { OrgProject } from "@/features/members/api";
import { rolesText } from "@/features/members/people";
import { AccessSwitch } from "@/features/members/ProjectAccessTable";
import { RoleToggles } from "@/features/members/RoleToggles";
import { InviteDialog } from "@/features/invitations/InviteDialog";
import type { InviteFormInitial } from "@/features/invitations/InviteForm";
import { InvitationsTab } from "@/features/invitations/InvitationsTab";
import { PROJECT_INVITATIONS } from "@/features/invitations/api";
import { useInvitations } from "@/features/invitations/hooks";
import { useInvitationsAvailable, useQaAvailable } from "@/features/organization/hooks";
import { projectPeopleApi, type ProjectAccessUpdate, type ProjectPerson } from "@/features/people/api";
import { PROJECT_PEOPLE_KEY, useProjectPeople } from "@/features/people/hooks";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { readMe } from "@/shared/api/me";
import { useAuth } from "@/shared/hooks/useAuth";
import { useShellMode } from "@/shared/hooks/useShellMode";
import { isLeadAssignable, PROJECT_ROLES, ROLE_LABELS, type ProjectRole } from "@/shared/roles";
import { Skeleton } from "@/shared/ui/Skeleton";
import { UnsavedChangesBar } from "@/shared/ui/UnsavedChangesBar";
import { cn } from "@/shared/ui/utils";

type Tab = "people" | "invitations";

/** The name a person goes by on the page: their name, else their email. */
function nameOf(person: ProjectPerson): string {
  return person.name?.trim() || person.email;
}

function sameAccess(a: ProjectAccessUpdate, person: ProjectPerson): boolean {
  if (a.access !== person.access) return false;
  return !a.access || (a.roles.length === person.roles.length && a.roles.every((role) => person.roles.includes(role)));
}

/**
 * A project's People (`/o/{org}/p/{key}/people`): every member of the organization with their access to this
 * project and their roles in it — for the project's Leads and project managers and the organization's managers. Changes
 * wait in the bar at the foot and go out together on Save changes, a request per person; one the server refuses stays, with
 * its reason under the person. An organization manager reaches every project and is not this page's to change. A Lead
 * switches only Developer and QA of people with access, and anyone only their own Developer and QA. "Invite to this
 * project" asks a new person in, as a member with access to this project only; its invitations are in the second tab — both
 * a manager's.
 */
export function ProjectPeoplePage() {
  const manages = useAuth((s) => s.hasRole("MANAGER") || s.hasRole("PROJECT_MANAGER"));
  const lead = useAuth((s) => s.hasRole("LEAD")) && !manages;
  const allowed = manages || lead;
  const meId = useAuth((s) => s.user?.id ?? null);
  const qaOrganization = useQaAvailable();
  const touch = useShellMode() === "phone";
  const queryClient = useQueryClient();
  const { data, isLoading, error, refetch } = useProjectPeople(allowed);
  const invitesAvailable = useInvitationsAvailable() && manages;
  const invitations = useInvitations(invitesAvailable, PROJECT_INVITATIONS);
  const [tab, setTab] = useState<Tab>("people");
  const [query, setQuery] = useState("");
  const [edits, setEdits] = useState<Record<string, ProjectAccessUpdate>>({});
  const [rowErrors, setRowErrors] = useState<Record<string, string>>({});
  const [saving, setSaving] = useState(false);
  const [saveError, setSaveError] = useState<string | null>(null);
  const [inviteDialog, setInviteDialog] = useState<{ key: string; initial?: InviteFormInitial } | null>(null);
  const refused = !allowed || (axios.isAxiosError(error) && error.response?.status === 403);

  const people = data?.people ?? [];
  const project: OrgProject | null = data ? { id: data.project.id, key: data.project.key, name: data.project.name, qa: data.project.qa } : null;
  // QA where the project has it — and where somebody holds it anyway, so that it can be taken away.
  const qaHere = qaOrganization && data?.project.qa !== false;
  const roles = PROJECT_ROLES.filter((role) => role !== "QA" || qaHere || people.some((person) => person.roles.includes("QA")));
  const wanted = query.trim().toLowerCase();
  const shown = people.filter((person) => !wanted || nameOf(person).toLowerCase().includes(wanted) || person.email.toLowerCase().includes(wanted));

  const accessOf = (person: ProjectPerson): ProjectAccessUpdate => edits[person.userId] ?? { access: person.access, roles: person.roles };
  const change = (person: ProjectPerson, next: ProjectAccessUpdate) => {
    setSaveError(null);
    setEdits((current) => {
      const rest = { ...current };
      if (sameAccess(next, person)) delete rest[person.userId];
      else rest[person.userId] = next;
      return rest;
    });
  };
  const changed = people.filter((person) => edits[person.userId] !== undefined);
  const lines = changed.map((person) => {
    const next = edits[person.userId];
    return `${nameOf(person)}: ${next.access ? rolesText(next.roles) : "no access"}`;
  });

  const save = async () => {
    setSaving(true);
    setSaveError(null);
    const results = await Promise.allSettled(changed.map((person) => projectPeopleApi.update(person.userId, edits[person.userId])));
    const failed: Record<string, string> = {};
    results.forEach((result, at) => {
      const person = changed[at];
      if (result.status === "rejected") failed[person.userId] = apiErrorMessage(result.reason, `Could not change ${nameOf(person)}'s access.`);
    });
    setRowErrors(failed);
    // What was saved leaves the bar; what was refused stays, for another try.
    setEdits((current) => Object.fromEntries(Object.entries(current).filter(([userId]) => failed[userId] !== undefined)));
    void queryClient.invalidateQueries({ queryKey: MEMBERS_KEY });
    // One's own Developer or QA changed: the pages' role-gated controls read the person again.
    if (changed.some((person) => person.userId === meId && failed[person.userId] === undefined)) void readMe();
    await queryClient.invalidateQueries({ queryKey: PROJECT_PEOPLE_KEY });
    const count = Object.keys(failed).length;
    if (count > 0) setSaveError(`Not saved for ${count === 1 ? "one person" : `${count} people`} — the reason is under ${count === 1 ? "them" : "each"}.`);
    setSaving(false);
  };

  const discard = () => {
    setEdits({});
    setRowErrors({});
    setSaveError(null);
  };

  return (
    <div className="max-w-6xl space-y-6">
      <div className="flex flex-wrap items-start justify-between gap-4">
        <div className="min-w-0">
          <h1 className="text-2xl font-bold text-gray-900">People</h1>
          <p className="mt-1 text-sm text-gray-600">
            Who works in {project?.name ?? "this project"}, and in which roles. Somebody with access and no role sees everything and changes
            nothing. The organization's managers reach every project.
          </p>
          {lead && (
            <p className="mt-2 rounded-lg bg-blue-50 px-3 py-2 text-sm text-blue-800">
              As a Lead you switch Developer, QA and Product Owner for people with access, yourself included; access, Lead and
              Project Manager are given by a Project Manager or an organization manager.
            </p>
          )}
        </div>
        {!refused && project && invitesAvailable && (
          <button
            type="button"
            onClick={() => setInviteDialog({ key: "new" })}
            className="inline-flex h-11 items-center gap-2 rounded-lg bg-blue-600 px-4 text-sm font-medium text-white hover:bg-blue-700 tablet:h-10 dark:hover:bg-blue-500"
          >
            <UserPlus className="h-4 w-4" aria-hidden="true" />
            <span className="hidden tablet:inline">Invite to this project</span>
            <span className="tablet:hidden">Invite</span>
          </button>
        )}
      </div>

      {refused ? (
        <p className="text-sm text-gray-600">Only the project's Leads and Project Managers, and the organization's managers, see this page.</p>
      ) : (
        <>
          <div role="tablist" aria-label="People" className="flex gap-1 border-b border-gray-200">
            <TabButton selected={tab === "people"} onClick={() => setTab("people")}>
              People ({people.length})
            </TabButton>
            {invitesAvailable && (
              <TabButton selected={tab === "invitations"} onClick={() => setTab("invitations")}>
                Invitations ({invitations.data?.openCount ?? 0})
              </TabButton>
            )}
          </div>

          {tab === "people" ? (
            <section role="tabpanel" aria-label="People" className="@container overflow-hidden rounded-xl border border-gray-200 bg-surface">
              <div className="border-b border-gray-200 p-3">
                <label className="relative flex max-w-sm items-center">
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
              ) : error || !project ? (
                <p className="p-6 text-center text-sm text-gray-600">
                  {apiErrorMessage(error, "Could not load the people.")}{" "}
                  <button type="button" onClick={() => refetch()} className="font-medium text-blue-700 hover:text-blue-900">
                    retry
                  </button>
                </p>
              ) : shown.length === 0 ? (
                <p className="p-6 text-center text-sm text-gray-500">No one matches</p>
              ) : (
                <>
                  {/* Narrow: a card per person. Drawn from the same rows as the table below; only one of the two is shown. */}
                  <ul className="flex flex-col divide-y divide-gray-100 @[40rem]:hidden" aria-label="People of the project">
                    {shown.map((person) => (
                      <PersonCard
                        key={person.userId}
                        person={person}
                        project={project}
                        roles={roles}
                        value={accessOf(person)}
                        self={person.userId === meId}
                        lead={lead}
                        error={rowErrors[person.userId]}
                        onChange={(next) => change(person, next)}
                      />
                    ))}
                  </ul>
                  <div className="hidden overflow-x-auto @[40rem]:block">
                    <table className="w-full min-w-[720px] border-collapse text-sm">
                      <thead>
                        <tr className="border-b border-gray-200 bg-gray-50">
                          <th scope="col" className="px-4 py-2.5 text-left text-[13px] font-semibold text-gray-600">Person</th>
                          <th scope="col" className="px-4 py-2.5 text-left text-[13px] font-semibold text-gray-600">Access</th>
                          {roles.map((role) => (
                            <th key={role} scope="col" className="w-[92px] px-2 py-2.5 text-center text-[13px] font-semibold text-gray-600">
                              {ROLE_LABELS[role]}
                            </th>
                          ))}
                        </tr>
                      </thead>
                      <tbody>
                        {shown.map((person) => (
                          <PersonTableRow
                            key={person.userId}
                            person={person}
                            project={project}
                            roles={roles}
                            value={accessOf(person)}
                            self={person.userId === meId}
                            lead={lead}
                            error={rowErrors[person.userId]}
                            onChange={(next) => change(person, next)}
                          />
                        ))}
                      </tbody>
                    </table>
                  </div>
                </>
              )}
            </section>
          ) : (
            <div role="tabpanel" className="rounded-xl border border-gray-200 bg-surface">
              {project && (
                <InvitationsTab
                  projects={[project]}
                  scope={PROJECT_INVITATIONS}
                  manageable={(item) => item.editable === true}
                  onInviteAgain={(initial) => setInviteDialog({ key: initial.email, initial })}
                />
              )}
            </div>
          )}
          {tab === "people" && (
            <UnsavedChangesBar lines={lines} saving={saving} error={saveError} touch={touch} onDiscard={discard} onSave={() => void save()} />
          )}
        </>
      )}

      {inviteDialog && project && (
        <InviteDialog
          key={inviteDialog.key}
          projects={[project]}
          project={project}
          scope={PROJECT_INVITATIONS}
          initial={inviteDialog.initial}
          onClose={() => setInviteDialog(null)}
          onSent={() => setTab("invitations")}
        />
      )}
    </div>
  );
}

function TabButton({ selected, onClick, children }: { selected: boolean; onClick: () => void; children: React.ReactNode }) {
  return (
    <button
      type="button"
      role="tab"
      aria-selected={selected}
      onClick={onClick}
      className={cn(
        "-mb-px border-b-2 px-4 py-2 text-sm font-medium",
        selected ? "border-blue-600 text-blue-700" : "border-transparent text-gray-600 hover:text-gray-900",
      )}
    >
      {children}
    </button>
  );
}

interface RowProps {
  person: ProjectPerson;
  project: OrgProject;
  roles: readonly (typeof PROJECT_ROLES)[number][];
  value: ProjectAccessUpdate;
  self: boolean;
  /** Whether the caller is a Lead of the project, not one of its managers: Developer, QA and Product Owner alone are theirs to switch. */
  lead: boolean;
  error?: string;
  onChange: (next: ProjectAccessUpdate) => void;
}

/** What may not be changed on a row, and why: its access switch, a role's box, and the line a narrow card shows. */
interface Limits {
  access: string | null;
  role: (role: ProjectRole) => string | null;
  note: string | null;
}

/** An organization manager's row is not this page's; on one's own row, and on any of a Lead's, only Developer, QA and Product Owner change. */
function limitsOf(person: ProjectPerson, self: boolean, lead: boolean): Limits {
  if (person.orgManager) {
    const why = `${nameOf(person)} manages the organization and reaches every project.`;
    return { access: why, role: () => why, note: why };
  }
  if (self) {
    return {
      access: "You can't change your own access here.",
      role: (role) => (isLeadAssignable(role) ? null : `You can't change your own ${ROLE_LABELS[role]} role here.`),
      note: "Only your own Developer, QA and Product Owner change here.",
    };
  }
  if (lead) {
    return {
      access: "Access is given by a Project Manager or an organization manager.",
      role: (role) => (isLeadAssignable(role) ? null : `${ROLE_LABELS[role]} is given by a Project Manager or an organization manager.`),
      note: null,
    };
  }
  return { access: null, role: () => null, note: null };
}

/** Turning access off clears the roles; ticking a role gives access. */
function toggledAccess(value: ProjectAccessUpdate): ProjectAccessUpdate {
  return value.access ? { access: false, roles: [] } : { access: true, roles: value.roles };
}

/** The person's name, address and chips, then what the row says: why it is locked, a missing token, a refusal. */
function PersonCell({ person, value, self, error }: { person: ProjectPerson; value: ProjectAccessUpdate; self: boolean; error?: string }) {
  const needsToken = !person.orgManager && value.access && value.roles.includes("DEVELOPER") && !person.hasGithubToken;
  return (
    <div className="min-w-0">
      <div className="flex flex-wrap items-center gap-1.5">
        <span className="font-medium text-gray-900 [overflow-wrap:anywhere]">{nameOf(person)}</span>
        {self && <span className="rounded-full bg-blue-50 px-1.5 py-0.5 text-[11px] font-semibold text-blue-700">You</span>}
        {person.orgManager && (
          <span className="rounded-md bg-blue-100 px-2 text-xs font-semibold leading-5 text-blue-800">Manager · all projects</span>
        )}
      </div>
      {person.name !== person.email && <p className="text-xs text-gray-500 [overflow-wrap:anywhere]">{person.email}</p>}
      {needsToken && <p className="mt-1 text-[13px] text-amber-700">No GitHub token for this project: their Developer work fails until they add one.</p>}
      {error && (
        <p role="alert" className="mt-1 whitespace-pre-line text-[13px] text-red-700">
          {error}
        </p>
      )}
    </div>
  );
}

function PersonTableRow({ person, project, roles, value, self, lead, error, onChange }: RowProps) {
  const limits = limitsOf(person, self, lead);
  const on = person.orgManager || value.access;
  return (
    <tr className={cn("border-t border-gray-100 align-top first:border-t-0", !on && "bg-gray-50")}>
      <th scope="row" className="px-4 py-3 text-left font-normal">
        <PersonCell person={person} value={value} self={self} error={error} />
      </th>
      <td className="px-4 py-3">
        <span className="inline-flex items-center gap-2" title={limits.access ?? undefined}>
          <AccessSwitch
            project={project}
            on={on}
            manager={limits.access !== null}
            label={`${nameOf(person)}'s access to ${project.name}`}
            onToggle={() => limits.access === null && onChange(toggledAccess(value))}
          />
          <span className={cn("text-[13px]", on ? "text-gray-900" : "text-gray-500")}>{person.orgManager ? "All projects" : on ? "On" : "No access"}</span>
        </span>
      </td>
      {roles.map((role) => (
        <td key={role} className="px-2 py-3 text-center">
          <input
            type="checkbox"
            aria-label={`${ROLE_LABELS[role]}: ${nameOf(person)}`}
            title={limits.role(role) ?? undefined}
            checked={on && value.roles.includes(role)}
            disabled={limits.role(role) !== null || !on}
            onChange={(e) => onChange({ access: true, roles: e.target.checked ? [...value.roles, role] : value.roles.filter((held) => held !== role) })}
            className="h-4 w-4 accent-blue-600"
          />
        </td>
      ))}
    </tr>
  );
}

function PersonCard({ person, project, roles, value, self, lead, error, onChange }: RowProps) {
  const limits = limitsOf(person, self, lead);
  const on = person.orgManager || value.access;
  return (
    <li className={cn("flex flex-col gap-3 px-4 py-3", !on && "bg-gray-50")}>
      <div className="flex items-start gap-3">
        <div className="min-w-0 flex-1">
          <PersonCell person={person} value={value} self={self} error={error} />
        </div>
        <span className="flex shrink-0" title={limits.access ?? undefined}>
          <AccessSwitch
            project={project}
            on={on}
            manager={limits.access !== null}
            label={`${nameOf(person)}'s access to ${project.name}`}
            onToggle={() => limits.access === null && onChange(toggledAccess(value))}
          />
        </span>
      </div>
      <RoleToggles
        roles={roles}
        value={on ? value.roles : []}
        disabled={!on}
        lockedWhy={limits.role}
        label={`${nameOf(person)}'s roles in ${project.name}`}
        onChange={(next) => onChange({ access: true, roles: next })}
      />
      {limits.note && <p className="text-xs text-gray-500">{limits.note}</p>}
    </li>
  );
}

function ListSkeleton() {
  return (
    <div className="flex flex-col gap-3 p-4" aria-busy="true">
      {Array.from({ length: 5 }).map((_, i) => (
        <div key={i} className="flex items-center gap-3">
          <div className="flex-1 space-y-1.5">
            <Skeleton className="h-3.5 w-40" />
            <Skeleton className="h-3 w-56" />
          </div>
          <Skeleton className="h-5 w-9 rounded-full" />
        </div>
      ))}
    </div>
  );
}
