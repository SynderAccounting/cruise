import { useEffect, useRef, useState, type ReactNode } from "react";
import { Link, useNavigate } from "react-router-dom";
import { useQueryClient } from "@tanstack/react-query";
import { Check, Loader2 } from "lucide-react";
import { tooManyAttempts } from "@/features/account/api";
import type { OrgProject } from "@/features/members/api";
import { NewProjectFields } from "@/features/projects/NewProjectDialog";
import { draftKey, draftReady, EMPTY_PROJECT_DRAFT, type NewProjectDraft } from "@/features/projects/projects";
import { InviteForm } from "@/features/invitations/InviteForm";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { readMe } from "@/shared/api/me";
import { useAuth } from "@/shared/hooks/useAuth";
import { ACCOUNT_ROUTES, LEGACY_ROUTES, orgPath } from "@/shared/routes";
import { CruiseLogo } from "@/shared/ui/CruiseLogo";
import { cn } from "@/shared/ui/utils";
import { onboardingApi, organizationRefusalCode, websiteProblem, type NewProject } from "./api";

type Step = 1 | 2 | 3;

const STEPS: { step: Step; label: string; optional?: boolean }[] = [
  { step: 1, label: "Organization" },
  { step: 2, label: "First project" },
  { step: 3, label: "Invite your team", optional: true },
];

/** The refusals of `POST /api/organizations` that send a person back to `/welcome` — nothing here is theirs to fix. */
const SEND_TO_WELCOME = new Set(["EMAIL_NOT_VERIFIED", "SIGNUP_NOT_OPEN"]);

/**
 * NewOrganization (`/organizations/new`): a verified person makes an organization and its first project in
 * one call, then lands on step 3 — invitations to it, or Skip — and on to its checklist. A person in no organization comes
 * here from `/welcome`; a member, from the switcher's "Create organization", and may go back to Cruise until the
 * organization is made. No app shell: the left rail is the only navigation, and Sign out at the foot is the way out
 * besides it. A refusal — the limit of organizations a person may make, say — is said above the step.
 */
export function NewOrganizationWizard() {
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const email = useAuth((s) => s.user?.email) ?? "";
  const member = useAuth((s) => (s.user?.organizations ?? []).length > 0);
  const logout = useAuth((s) => s.logout);
  const setCurrentOrg = useAuth((s) => s.setCurrentOrg);
  const [step, setStep] = useState<Step>(1);

  const [name, setName] = useState("");
  const [website, setWebsite] = useState("");
  const [project, setProject] = useState<NewProjectDraft>(EMPTY_PROJECT_DRAFT);

  const [touched, setTouched] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  // Once the organization exists, step 1 and 2 are done for good: Edit would only lead to a second organization.
  const [created, setCreated] = useState(false);
  // The organization made here: step 3's invitations go to it, so every request names it until the wizard is left.
  const madeOrg = useRef<string | null>(null);
  useEffect(
    () => () => {
      if (madeOrg.current && useAuth.getState().currentOrgId === madeOrg.current) setCurrentOrg(null);
    },
    [setCurrentOrg],
  );
  // The project step 3's invite form offers access to — null when it could not be made (projectProblem, §6).
  const [madeProject, setMadeProject] = useState<NewProject | null>(null);
  // Where the new organization's pages are: its checklist is the way on from step 3.
  const [checklist, setChecklist] = useState<string>("/");

  const nameProblem = name.trim() ? (name.trim().length > 200 ? "At most 200 characters" : null) : "Enter your organization's name";
  const siteProblem = websiteProblem(website);

  const next = () => {
    setTouched(true);
    if (nameProblem || siteProblem) return;
    setTouched(false);
    setError(null);
    setStep(2);
  };

  const create = async () => {
    if (!draftReady(project)) return;
    setError(null);
    setBusy(true);
    try {
      const res = await onboardingApi.create({
        name: name.trim(),
        website: website.trim() || null,
        project: { name: project.name.trim(), key: draftKey(project) },
      });
      // The app must know the new organization — its sidebar, its role, its project list — before anything navigates there;
      // nothing cached of another organization's may show as the new one's.
      const fresh = await readMe();
      queryClient.clear();
      madeOrg.current = res.organization.id;
      setCurrentOrg(res.organization.id);
      const slug = res.organization.slug ?? fresh?.organizations?.find((membership) => membership.id === res.organization.id)?.slug;
      const start = slug ? orgPath(slug, "getStarted") : "/";
      setChecklist(start);
      if (res.projectProblem) {
        navigate(start, {
          state: { projectProblem: res.projectProblem, organizationName: res.organization.name },
        });
        return;
      }
      setMadeProject(res.project);
      setCreated(true);
      setStep(3);
    } catch (err) {
      const code = organizationRefusalCode(err);
      if (code && SEND_TO_WELCOME.has(code)) {
        navigate(ACCOUNT_ROUTES.welcome, { replace: true });
        return;
      }
      setError(tooManyAttempts(err) ?? apiErrorMessage(err, "Could not create the organization."));
    } finally {
      setBusy(false);
    }
  };

  const signOut = () => {
    logout();
    navigate(ACCOUNT_ROUTES.signIn);
  };

  return (
    <div className="min-h-screen bg-gray-50 px-4 py-10">
      <div className="mx-auto w-full max-w-[880px] rounded-xl border border-gray-200 bg-surface p-6 sm:p-8">
        <CruiseLogo />
        <h1 className="mb-1 mt-7 text-2xl font-semibold text-gray-900">{member ? "Create an organization" : "Create your organization"}</h1>
        <p className="text-sm text-gray-600">Three steps. The last one is optional.</p>

        <div className="mt-8 grid grid-cols-1 gap-8 sm:grid-cols-[200px_1fr]">
          <ol aria-label="Steps" className="flex gap-2 overflow-x-auto sm:flex-col sm:gap-1 sm:overflow-visible">
            {STEPS.map((item) => (
              <RailItem
                key={item.step}
                item={item}
                current={step}
                active={item.step === step}
                onEdit={!created && item.step < step ? () => setStep(item.step) : undefined}
                summary={
                  item.step === 1 && step > 1
                    ? [name, website.trim()].filter(Boolean).join(" · ")
                    : item.step === 2 && step > 2
                      ? `${project.name.trim()} · ${draftKey(project)}`
                      : undefined
                }
              />
            ))}
          </ol>

          <div>
            {error && (
              <p role="alert" className="mb-4 whitespace-pre-line rounded-lg border border-red-200 bg-red-50 px-3 py-2 text-sm text-red-800">
                {error}
              </p>
            )}
            {step === 1 && (
              <StepOrganization
                name={name}
                website={website}
                nameError={touched ? nameProblem : null}
                websiteError={touched ? siteProblem : null}
                onNameChange={setName}
                onWebsiteChange={setWebsite}
                onNext={next}
              />
            )}
            {step === 2 && (
              <StepProject draft={project} onChange={setProject} busy={busy} onBack={() => setStep(1)} onCreate={() => void create()} />
            )}
            {step === 3 && (
              <StepInvite project={madeProject} onContinue={() => navigate(checklist)} onSkip={() => navigate(checklist)} />
            )}
          </div>
        </div>

        <div className="mt-8 flex flex-wrap items-center justify-between gap-3 border-t border-gray-200 pt-5 text-sm text-gray-600">
          <span>
            Signed in as {email} <span aria-hidden="true">·</span>{" "}
            <button type="button" onClick={signOut} className="font-medium text-gray-700 hover:text-blue-800">
              Sign out
            </button>
          </span>
          {/* A member who changes their mind goes back to their organizations — until the new one is made. */}
          {member && !created && (
            <Link to={LEGACY_ROUTES.home} className="font-medium text-gray-700 hover:text-blue-800">
              Back to Cruise
            </Link>
          )}
        </div>
      </div>
    </div>
  );
}

function RailItem({
  item,
  current,
  active,
  summary,
  onEdit,
}: {
  item: { step: Step; label: string; optional?: boolean };
  current: Step;
  active: boolean;
  summary?: string;
  onEdit?: () => void;
}) {
  const done = item.step < current;
  const ref = useRef<HTMLLIElement>(null);

  // Below `sm`, the rail scrolls sideways: without this, the current step can sit partly or fully past the right edge
  // (unreachable, its label cut off) instead of scrolled into view.
  useEffect(() => {
    if (active) ref.current?.scrollIntoView({ block: "nearest", inline: "nearest" });
  }, [active]);

  return (
    <li ref={ref} className="flex min-w-[220px] items-start gap-3 sm:min-w-0 sm:py-2">
      <span
        aria-hidden="true"
        className={cn(
          "mt-0.5 inline-grid h-6 w-6 shrink-0 place-items-center rounded-full text-xs font-semibold",
          done ? "bg-emerald-100 text-emerald-700" : active ? "bg-blue-600 text-white" : "bg-gray-100 text-gray-500",
        )}
      >
        {done ? <Check className="h-3.5 w-3.5" /> : item.step}
      </span>
      <div className="min-w-0">
        <p className={cn("text-sm font-medium", active ? "text-gray-900" : "text-gray-700")}>
          {item.label}
          {item.optional && <span className="ml-1.5 font-normal text-gray-400">Optional</span>}
        </p>
        {done && summary && <p className="truncate text-xs text-gray-500">{summary}</p>}
        {done && onEdit && (
          <button type="button" onClick={onEdit} className="text-xs font-medium text-blue-700 hover:text-blue-900">
            Edit
          </button>
        )}
      </div>
    </li>
  );
}

function StepOrganization({
  name,
  website,
  nameError,
  websiteError,
  onNameChange,
  onWebsiteChange,
  onNext,
}: {
  name: string;
  website: string;
  nameError: string | null;
  websiteError: string | null;
  onNameChange: (value: string) => void;
  onWebsiteChange: (value: string) => void;
  onNext: () => void;
}) {
  return (
    <form
      onSubmit={(e) => {
        e.preventDefault();
        onNext();
      }}
      className="space-y-4"
      noValidate
    >
      <label className="block">
        <span className="mb-1 block text-sm font-medium text-gray-700">Organization name</span>
        <input
          type="text"
          autoFocus
          maxLength={200}
          value={name}
          onChange={(e) => onNameChange(e.target.value)}
          aria-invalid={nameError ? true : undefined}
          className="input"
        />
        {nameError && <span className="mt-1 block text-xs text-red-700">{nameError}</span>}
      </label>
      <label className="block">
        <span className="mb-1 block text-sm font-medium text-gray-700">
          Website <span className="font-normal text-gray-500">(optional)</span>
        </span>
        <input
          type="url"
          inputMode="url"
          placeholder="https://acme.example"
          value={website}
          onChange={(e) => onWebsiteChange(e.target.value)}
          aria-invalid={websiteError ? true : undefined}
          className="input"
        />
        {websiteError && <span className="mt-1 block text-xs text-red-700">{websiteError}</span>}
      </label>
      <p className="text-[13px] text-gray-500">
        Joining your company's existing organization instead? Ask its manager to invite this address.
      </p>
      <div className="flex justify-end pt-2">
        <button type="submit" className="inline-flex h-10 items-center rounded-lg bg-blue-600 px-4 text-sm font-medium text-white hover:bg-blue-700 dark:hover:bg-blue-500">
          Next
        </button>
      </div>
    </form>
  );
}

function StepProject({
  draft,
  onChange,
  busy,
  onBack,
  onCreate,
}: {
  draft: NewProjectDraft;
  onChange: (draft: NewProjectDraft) => void;
  busy: boolean;
  onBack: () => void;
  onCreate: () => void;
}) {
  return (
    <form
      onSubmit={(e) => {
        e.preventDefault();
        onCreate();
      }}
      className="space-y-4"
      noValidate
    >
      <p className="text-sm text-gray-600">Tasks, their documents and the people working on them live in a project. You can add more projects later.</p>
      <NewProjectFields draft={draft} onChange={onChange} note={(address) => <>{address} · stays the same if you rename the project</>} />
      <div className="flex items-center justify-between pt-2">
        <button
          type="button"
          onClick={onBack}
          disabled={busy}
          className="inline-flex h-10 items-center rounded-lg px-4 text-sm font-medium text-gray-700 hover:bg-gray-100 disabled:opacity-50"
        >
          Back
        </button>
        <button
          type="submit"
          disabled={busy || !draftReady(draft)}
          className="inline-flex h-10 items-center gap-2 rounded-lg bg-blue-600 px-4 text-sm font-medium text-white hover:bg-blue-700 dark:hover:bg-blue-500 disabled:opacity-50"
        >
          {busy && <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />}
          {busy ? "Creating…" : "Create organization"}
        </button>
      </div>
    </form>
  );
}

/**
 * Step 3: Invite's own form body, so the organization's first invitations go out before the checklist
 * even opens. [project] is the one step 2 just made (null when it could not be — the checklist offers Create project
 * instead). A running "Invited: …" line survives each send; Skip for now and Continue both land on the checklist —
 * Continue for someone who is done inviting, Skip for now for someone who would rather do it later from Members.
 */
function StepInvite({ project, onContinue, onSkip }: { project: NewProject | null; onContinue: () => void; onSkip: () => void }): ReactNode {
  const [invited, setInvited] = useState<string[]>([]);
  const projects: OrgProject[] = project ? [{ id: project.id, key: project.key, name: project.name, qa: true }] : [];

  return (
    <div className="space-y-4">
      <InviteForm
        projects={projects}
        onSent={(result) =>
          setInvited((list) => (list.includes(result.invitation.email) ? list : [...list, result.invitation.email]))
        }
      />
      {invited.length > 0 && (
        <p className="text-[13px] text-gray-600">
          Invited: <span className="text-gray-900">{invited.join(" · ")}</span>
        </p>
      )}
      <div className="flex items-center justify-between gap-3 pt-2">
        <button type="button" onClick={onSkip} className="inline-flex h-10 items-center rounded-lg px-4 text-sm font-medium text-gray-700 hover:bg-gray-100">
          Skip for now
        </button>
        <button type="button" onClick={onContinue} className="inline-flex h-10 items-center rounded-lg bg-blue-600 px-4 text-sm font-medium text-white hover:bg-blue-700 dark:hover:bg-blue-500">
          Continue
        </button>
      </div>
    </div>
  );
}
