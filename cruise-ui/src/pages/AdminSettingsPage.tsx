import { ADMIN_SETTINGS_API } from "@/features/admin/settingsApi";
import { EmailTestPanel } from "@/features/settings/EmailTestPanel";
import { useSettingsView } from "@/features/settings/hooks";
import { SessionSandboxPanel } from "@/features/settings/SessionSandboxPanel";
import { SettingsApiProvider } from "@/features/settings/SettingsApiContext";
import { PLATFORM_LABELS, PLATFORM_SECTION, platformSections } from "@/features/settings/workspace/sections";
import { SettingsWorkspace, type SettingsPageConfig } from "@/features/settings/workspace/SettingsWorkspace";

/**
 * Platform settings (`/admin/settings`): the server's own settings on the settings workspace, over
 * `/api/admin/settings/**` ([ADMIN_SETTINGS_API]) — every write audited in the platform's log, never in an organization's.
 * Its sections are in two groups, Server and Access; Execution & paths shows whether the session sandbox can run here, Email
 * sends a test message. A section is in the address (`?section=s-sign-up`, the Organizations page's "Change").
 */
export function AdminSettingsPage() {
  return (
    <SettingsApiProvider value={ADMIN_SETTINGS_API}>
      <PlatformSettings />
    </SettingsApiProvider>
  );
}

function PlatformSettings() {
  const { data: view, error, refetch } = useSettingsView("PLATFORM");
  const sections = platformSections(view);
  const sandbox = view?.entries.find((entry) => entry.key === "delivery.session-sandbox")?.value ?? null;

  const config: SettingsPageConfig = {
    level: "PLATFORM",
    title: "Platform settings",
    crumb: "Platform admin",
    view,
    status: { error, retry: () => void refetch(), what: "the server's settings" },
    waiting: !view,
    sections,
    fallback: sections[0]?.id ?? PLATFORM_SECTION.executionPaths,
    labels: PLATFORM_LABELS,
    extras: (section) => ({
      panel: section.id === PLATFORM_SECTION.executionPaths ? <SessionSandboxPanel setting={sandbox} /> : section.id === PLATFORM_SECTION.email ? <EmailTestPanel /> : undefined,
    }),
  };
  return <SettingsWorkspace config={config} />;
}
