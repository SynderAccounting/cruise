import { useState } from "react";
import { Link } from "react-router-dom";
import { ArrowUpRight, Check, Copy, Loader2 } from "lucide-react";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { useOrgSlug } from "@/shared/hooks/useAuth";
import { orgPath, projectPath } from "@/shared/routes";
import { cn } from "@/shared/ui/utils";
import type { SettingsViewProject } from "../api";
import { ConnectionTestButton } from "../ConnectionTest";
import { hasConnectionTest } from "../fieldMeta";
import { useConnectionCheck } from "../hooks";
import type { WorkspaceSection } from "./sections";
import type { SettingsDraft } from "./useSettingsDraft";

/** A connection section's name of its connection test: its id without the `c-`. */
const testName = (section: WorkspaceSection) => section.id.slice(2);

/**
 * Why Test connection waits: a change of this connection is typed but not saved, and the test reads the saved values — or
 * the page changes and tests nothing for this person (a demo account's), so the check never runs by itself either.
 */
function blockedBy(section: WorkspaceSection, draft: SettingsDraft): string | undefined {
  if (draft.readOnlyNote) return draft.readOnlyNote;
  return section.entries.some((entry) => draft.state(entry).dirty) ? "Save your changes to test them" : undefined;
}

/**
 * What a connection's banner says: whether its values are set and — once they are — whether it works now, by the server's
 * own check of it. `tone` colours it: `ok` works, `down` does not (with [reason]), `off` is not set or not tested.
 */
interface Live {
  tone: "ok" | "down" | "off";
  label: string;
  checking: boolean;
  /** Why it is not working, or why it could not be tested. */
  reason?: string;
  /** Test connection: the check again. */
  test: () => void;
  testable: boolean;
  blocked?: string;
}

/**
 * The live state of [section]'s connection. Its check runs by itself once every value is saved and nothing typed waits to be
 * saved; until it has an answer the banner says Checking. A card with a value missing says which, as before — Test
 * connection still asks, and its answer shows here too.
 */
function useLive(section: WorkspaceSection, draft: SettingsDraft, level?: "ORG"): Live {
  const name = testName(section);
  const testable = hasConnectionTest(name);
  const blocked = blockedBy(section, draft);
  const check = useConnectionCheck(name, level, testable && !!section.connected && !blocked);
  const test = () => void check.refetch();
  const base = { checking: check.isFetching, test, testable, blocked };
  const set = section.status ?? (section.connected ? "Connected" : "Not set");
  if (!testable) return { ...base, tone: section.connected ? "ok" : "off", label: set };
  if (check.isFetching) return { ...base, tone: "off", label: "Checking…" };
  // The test itself was refused (no right to it, the integration not allowed): said as it is, not as a broken connection.
  if (check.isError) return { ...base, tone: "off", label: "Not tested", reason: apiErrorMessage(check.error, "The connection could not be tested.") };
  if (check.data) {
    return check.data.status === "UP"
      ? { ...base, tone: "ok", label: section.connected ? set : "Connected" }
      : { ...base, tone: "down", label: "Not working", reason: check.data.reason ?? "Its check failed, and gave no reason." };
  }
  // No answer yet: a value is missing, or typed changes wait to be saved.
  return { ...base, tone: "off", label: section.connected ? "Saved, not tested" : set };
}

function Status({ live }: { live: Live }) {
  return (
    <span
      className={cn(
        "inline-flex items-center gap-2 text-sm font-semibold",
        live.tone === "ok" ? "text-green-700" : live.tone === "down" ? "text-red-700" : "text-gray-600",
      )}
    >
      {live.checking ? (
        <Loader2 aria-hidden="true" className="h-3.5 w-3.5 animate-spin" />
      ) : (
        <span
          aria-hidden="true"
          className={cn(
            "h-2.5 w-2.5 rounded-full border-[1.5px]",
            live.tone === "ok" ? "border-green-600 bg-green-600" : live.tone === "down" ? "border-red-600 bg-red-600" : "border-gray-400",
          )}
        />
      )}
      {live.label}
    </span>
  );
}

/** Why the connection is not working, on a line of its own under the banner's row: read without a hover. */
function Reason({ live }: { live: Live }) {
  if (!live.reason || live.checking) return null;
  return (
    <p role={live.tone === "down" ? "alert" : "status"} className={cn("basis-full text-[13px] whitespace-pre-line", live.tone === "down" ? "text-red-700" : "text-gray-600")}>
      {live.reason}
    </p>
  );
}

/**
 * A project's connection: whether it is set, that it follows the organization, Test connection, and Organization settings —
 * the way there only for whoever may open them ([orgLink]). On a Project Manager's or Lead's page, a connection only an organization
 * manager changes ([orgManaged]) says so.
 */
export function ProjectConnectionBanner({
  section,
  draft,
  organization,
  project,
  orgLink = true,
  orgManaged = false,
}: {
  section: WorkspaceSection;
  draft: SettingsDraft;
  organization: string;
  project: string;
  orgLink?: boolean;
  orgManaged?: boolean;
}) {
  const orgSlug = useOrgSlug();
  const live = useLive(section, draft);
  return (
    <div className="flex flex-wrap items-center gap-x-4 gap-y-2 rounded-xl border border-gray-200 bg-surface px-4 py-3">
      <Status live={live} />
      <span className="min-w-0 flex-[1_1_220px] text-[13px] text-gray-600">
        {orgManaged
          ? `Follows ${organization}. Changed by an organization manager.`
          : `Follows ${organization}. A value set here applies to ${project} only.`}
      </span>
      {live.testable && <ConnectionTestButton testing={live.checking} onTest={live.test} blocked={live.blocked} />}
      {orgLink && (
        <Link to={orgPath(orgSlug, "settings", `section=${section.id}`)} className="inline-flex items-center gap-1 text-[13px] font-medium text-link hover:underline">
          Organization settings
          <ArrowUpRight className="h-3.5 w-3.5" aria-hidden="true" />
        </Link>
      )}
      <Reason live={live} />
    </div>
  );
}

/** An organization's connection: whether it is set, the projects that set one of its values for themselves, and its test. */
export function OrgConnectionBanner({ section, draft }: { section: WorkspaceSection; draft: SettingsDraft }) {
  const overriddenIn = section.entries
    .flatMap((entry) => entry.overriddenIn)
    .filter((project, i, all) => all.findIndex((other) => other.id === project.id) === i);
  const live = useLive(section, draft, "ORG");
  return (
    <div className="flex flex-wrap items-center gap-x-4 gap-y-2 rounded-xl border border-gray-200 bg-surface px-4 py-3">
      <Status live={live} />
      <span className="min-w-0 flex-[1_1_220px] text-[13px] text-gray-600">
        {overriddenIn.length === 0 ? "Every project uses it as it is set here." : <OverriddenIn projects={overriddenIn} sectionId={section.id} />}
      </span>
      {live.testable && <ConnectionTestButton testing={live.checking} onTest={live.test} blocked={live.blocked} />}
      <Reason live={live} />
    </div>
  );
}

/** The projects that set one of the connection's values for themselves — each a link to its settings. */
function OverriddenIn({ projects, sectionId }: { projects: SettingsViewProject[]; sectionId: string }) {
  const orgSlug = useOrgSlug();
  return (
    <>
      Set for themselves in:{" "}
      {projects.map((project, i) => (
        <span key={project.id}>
          {i > 0 && ", "}
          <Link to={projectPath(orgSlug, project.key, "settings", `section=${sectionId}`)} className="font-medium text-link hover:underline">
            {project.name}
          </Link>
        </span>
      ))}
    </>
  );
}

/** The Slack request URLs a manager pastes into the app's settings — the organization names itself. */
export function SlackRequestUrls({ slug }: { slug: string }) {
  const origin = import.meta.env.VITE_API_URL || window.location.origin;
  return (
    <div className="rounded-xl border border-gray-200 bg-surface px-4 py-3.5">
      <p className="text-[13px] font-medium text-gray-700">Request URLs for the Slack app</p>
      <div className="mt-2 space-y-2">
        <CopyRow label="Slash command" url={`${origin}/api/slack/${slug}/command`} />
        <CopyRow label="Interactivity" url={`${origin}/api/slack/${slug}/interactive`} />
        <CopyRow label="Events" url={`${origin}/api/slack/${slug}/events`} />
      </div>
    </div>
  );
}

/** An address to paste elsewhere, with Copy. */
export function CopyRow({ label, url }: { label: string; url: string }) {
  const [status, setStatus] = useState<"idle" | "copied" | "failed">("idle");
  const copy = async () => {
    try {
      await navigator.clipboard.writeText(url);
      setStatus("copied");
    } catch {
      setStatus("failed");
    }
    setTimeout(() => setStatus("idle"), 2000);
  };
  return (
    <div className="flex flex-wrap items-center gap-2 text-[13px]">
      <span className="w-24 shrink-0 text-gray-600">{label}</span>
      <code className="min-w-0 flex-1 overflow-x-auto rounded-md bg-gray-50 px-2.5 py-1.5 text-gray-800">{url}</code>
      <button
        type="button"
        onClick={copy}
        className="inline-flex items-center gap-1 rounded-md border border-gray-200 bg-surface px-2.5 py-1.5 font-medium text-gray-700 hover:bg-gray-50"
      >
        {status === "copied" ? <Check className="h-3.5 w-3.5 text-green-700" /> : <Copy className="h-3.5 w-3.5" />}
        {status === "copied" ? "Copied" : "Copy"}
      </button>
      {status === "failed" && <span className="w-full text-red-700">Couldn't copy — select the address and copy it.</span>}
    </div>
  );
}
